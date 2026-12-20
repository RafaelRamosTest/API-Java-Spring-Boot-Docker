$ErrorActionPreference = 'Stop'
$pgId = $null
$mongoId = $null
$redisId = $null
$previous = @{}
$variables = @('CUSTOMER_TEST_JDBC_URL', 'CUSTOMER_TEST_PG_USER', 'CUSTOMER_TEST_PG_PASSWORD', 'CUSTOMER_TEST_MONGO_URI', 'CUSTOMER_TEST_REDIS_PORT')
foreach ($name in $variables) {
    $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}

function Invoke-Docker {
    $result = & docker @args
    if ($LASTEXITCODE -ne 0) { throw "Docker command failed (exit $LASTEXITCODE)." }
    return $result
}

try {
    $suffix = [guid]::NewGuid().ToString('N')
    $pgPassword = [guid]::NewGuid().ToString('N')
    $mongoPassword = [guid]::NewGuid().ToString('N')
    $pgId = Invoke-Docker create --name "customer-it-pg-$suffix" --rm -p '127.0.0.1::5432' `
        -e POSTGRES_USER=integration -e "POSTGRES_PASSWORD=$pgPassword" -e POSTGRES_DB=integration postgres:16-alpine
    $mongoId = Invoke-Docker create --name "customer-it-mongo-$suffix" --rm -p '127.0.0.1::27017' `
        -e MONGO_INITDB_ROOT_USERNAME=integration -e "MONGO_INITDB_ROOT_PASSWORD=$mongoPassword" mongo:latest
    $redisId = Invoke-Docker create --name "customer-it-redis-$suffix" --rm -p '127.0.0.1::6379' redis:7.4-alpine
    Invoke-Docker start $pgId | Out-Null
    Invoke-Docker start $mongoId | Out-Null
    Invoke-Docker start $redisId | Out-Null

    $deadline = (Get-Date).AddMinutes(3)
    do {
        $ErrorActionPreference = 'Continue'
        try {
            & docker exec $pgId pg_isready -h 127.0.0.1 -U integration -d integration 2>$null | Out-Null
            $pgReady = $LASTEXITCODE -eq 0
            & docker exec $mongoId mongosh --quiet --host 127.0.0.1 -u integration -p $mongoPassword `
                --authenticationDatabase admin --eval 'db.adminCommand({ping:1}).ok' 2>$null | Out-Null
            $mongoReady = $LASTEXITCODE -eq 0
            & docker exec $redisId redis-cli ping 2>$null | Out-Null
            $redisReady = $LASTEXITCODE -eq 0
        } finally {
            $ErrorActionPreference = 'Stop'
        }
        if ($pgReady -and $mongoReady -and $redisReady) { break }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $deadline)
    if (-not ($pgReady -and $mongoReady -and $redisReady)) { throw 'Timed out waiting for isolated databases.' }

    $ddl = 'CREATE TABLE customers (id SERIAL PRIMARY KEY, nome VARCHAR(50) NOT NULL, cpf VARCHAR(11) NOT NULL UNIQUE, data_nascimento DATE NOT NULL, telefone VARCHAR(11) NOT NULL, sexo VARCHAR(9) NOT NULL, status VARCHAR(7) NOT NULL, data_criacao TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)'
    Invoke-Docker exec $pgId psql -U integration -d integration -v ON_ERROR_STOP=1 -c $ddl | Out-Null
    $auxDdl = Get-Content -Raw (Join-Path $PSScriptRoot 'src\main\resources\customer-auxiliary-schema.sql')
    for ($i = 0; $i -lt 2; $i++) {
        $auxDdl | & docker exec -i $pgId psql -U integration -d integration -v ON_ERROR_STOP=1 | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "Auxiliary schema application failed (exit $LASTEXITCODE)." }
    }
    $pgPort = (Invoke-Docker port $pgId '5432/tcp') -replace '^.*:', ''
    $mongoPort = (Invoke-Docker port $mongoId '27017/tcp') -replace '^.*:', ''
    $redisPort = (Invoke-Docker port $redisId '6379/tcp') -replace '^.*:', ''
    $env:CUSTOMER_TEST_JDBC_URL = "jdbc:postgresql://127.0.0.1:$pgPort/integration"
    $env:CUSTOMER_TEST_PG_USER = 'integration'
    $env:CUSTOMER_TEST_PG_PASSWORD = $pgPassword
    $env:CUSTOMER_TEST_MONGO_URI = "mongodb://integration:${mongoPassword}@127.0.0.1:$mongoPort/integration?authSource=admin"
    $env:CUSTOMER_TEST_REDIS_PORT = $redisPort
    & mvn -f (Join-Path $PSScriptRoot 'pom.xml') '-Dtest=CustomerRealDatabasesTest' '-Dcustomer.integration=true' test
    if ($LASTEXITCODE -ne 0) { throw "Integration test failed (exit $LASTEXITCODE)." }
} finally {
    $cleanupFailed = $false
    $ErrorActionPreference = 'Continue'
    foreach ($id in @($redisId, $mongoId, $pgId)) {
        if ($id) {
            & docker rm -f $id | Out-Null
            if ($LASTEXITCODE -ne 0) {
                Write-Warning "Could not remove test container $id."
                $cleanupFailed = $true
            }
        }
    }
    $ErrorActionPreference = 'Stop'
    foreach ($name in $variables) {
        [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process')
    }
    if ($cleanupFailed) { throw 'Failed to remove one or more test containers.' }
}
