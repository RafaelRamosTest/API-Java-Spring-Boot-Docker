# Customer service

Java 17 / Spring Boot 3. PostgreSQL armazena clientes e operacoes; Kafka transporta
notificacoes de escrita; Redis acelera listagens e consultas por CPF; MongoDB recebe auditoria.
Clientes sao compartilhados entre todos os usuarios autenticados. Operacoes, nao:
somente o mesmo `sub` do JWT que as criou pode consulta-las.

## Preparacao e integracao

1. Preserve a tabela `customers` existente, seus defaults e `UNIQUE (cpf)`. Antes
   de iniciar **qualquer** instancia, aplique `src\main\resources\customer-auxiliary-schema.sql`
   no mesmo banco/esquema PostgreSQL, usando uma conta com permissao DDL. O script e
   idempotente para uma instalacao nova/ja aplicada; reaplique-o para criar o indice
   `customer_operations_failed_audit_idx` usado pela auditoria de falhas. Nao converte versoes diferentes
   preexistentes das tabelas auxiliares. Nao recria nem altera `customers`.
   Exemplo PowerShell: `psql "<conexao>" -v ON_ERROR_STOP=1 -f customer-service\src\main\resources\customer-auxiliary-schema.sql`.
   A conta da aplicacao precisa de SELECT/INSERT/UPDATE nas tabelas auxiliares,
   alem das permissoes existentes em `customers` e sua sequencia.
2. Crie previamente o topico Kafka (default `customer-writes-v1`) e conceda
   permissao de leitura, escrita e acesso ao grupo. Configure brokers anunciados
   alcancaveis por todas as instancias. Nao use o topico de Activity.
3. Configure `POSTGRES_JDBC_URL`, `POSTGRES_USER`, `POSTGRES_PASSWORD`,
   `SPRING_DATA_MONGODB_URI`, `AUTH0_DOMAIN` (sem protocolo/barra),
   `AUTH0_AUDIENCE`, `SPRING_KAFKA_BOOTSTRAP_SERVERS`, `SPRING_DATA_REDIS_HOST`, `REDIS_PORT`
   e `CUSTOMER_ENCRYPTION_KEY`. O gateway de customers usa `http://localhost:8083`
   e encaminha inclusive
   `GET /customers/operations/{operationId}` sem remover o bearer token.
   `SERVER_PORT` e opcional (8080). `CUSTOMER_KAFKA_TOPIC` e
   `CUSTOMER_KAFKA_GROUP` sao opcionais (defaults `customer-writes-v1` e
   `customer-service-v1`); use o mesmo grupo e banco em todas as replicas.
   `REDIS_PASSWORD`, `REDIS_CONNECT_TIMEOUT`, `REDIS_TIMEOUT`,
   `CUSTOMER_DISPATCH_INTERVAL_MS` e `CUSTOMER_AUDIT_INTERVAL_MS` sao opcionais;
   os intervalos padrao sao 5000 ms.
4. `CUSTOMER_ENCRYPTION_KEY` e obrigatoria e deve ser base64 de **32 bytes aleatorios**,
   exclusiva deste servico e igual em todas as instancias. Gere e armazene-a em um
   gerenciador de segredos; nao a versione. Em PowerShell, por exemplo, gere uma vez
   com `[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))`
   (em PowerShell/.NET antigo use `RandomNumberGenerator.Create().GetBytes`).
   Perder/trocar a chave torna operacoes pendentes indecifraveis; nao ha rotacao
   automatica. Planeje migracao das pendencias e limpeza do Redis antes de troca.
5. Proteja rede, credenciais e trafego entre servicos: configure TLS/autenticacao
   do PostgreSQL, MongoDB, Redis e Kafka conforme o ambiente (por exemplo,
   `SPRING_DATA_REDIS_SSL_ENABLED=true` e propriedades Spring Kafka para SASL/TLS);
   os defaults locais nao habilitam TLS. Restringir ACLs do topico, banco, Redis e
   MongoDB; nunca registrar corpos, CPF, credenciais ou valores descriptografados.
   JWT exige assinatura, emissor `https://<AUTH0_DOMAIN>/`, audiencia e validade.

Para build, `mvn -f customer-service\pom.xml package` e
`docker build -t customer-service customer-service`.

## API

Todas as rotas exigem JWT, exceto `GET /actuator/health`.
As requisicoes a `/customers` sao registradas no log do container com metodo,
rota padronizada, status e duracao. Cabecalhos, parametros de consulta e corpos
nao sao registrados; rotas nao identificadas usam `/customers/[unknown]`.

* `POST /customers`: recebe `nome`, `cpf`, `dataNascimento`, `telefone`, `sexo`.
  O status inicial e `ATIVO`.
* `PUT /customers/{id}`: recebe `nome`, `dataNascimento`, `telefone`, `sexo`,
  `status`. CPF nao pode ser enviado/alterado.
* Ambos retornam **200** apos persistir a operacao e seu payload cifrado no
  PostgreSQL, nao apos concluir a escrita de cliente. A resposta contem `id`,
  `message` e `operationId`.
* `GET /customers/operations/{operationId}` retorna 200 com `PENDING`,
  `SUCCEEDED` (e `customerId`) ou `FAILED` (e `codigo`). Falhas definitivas:
  `CPF_DUPLICADO` ou `CLIENTE_NAO_ENCONTRADO`. A operacao inexistente ou de outro
  `sub` retorna 404 `OPERACAO_NAO_ENCONTRADA`. `SUCCEEDED` confirma PostgreSQL,
  nao a gravacao da auditoria no MongoDB.
* `GET /customers` retorna 10 cadastros por pagina e o total correspondente
  ao filtro aplicado. Use `?pagina=1` (pagina inicial, padrao) e opcionalmente
  `&status=ATIVO|INATIVO`. A resposta inclui `total`, `pagina` e `cadastros`.
* `POST /customers/consultas` recebe `{"cpf":"12345678901"}`, retornando
  cliente ativo, 409 `CADASTRO_INATIVO` ou 404 `CLIENTE_NAO_ENCONTRADO`.

CPF e telefone sao strings de 11 digitos ASCII (telefone inclui DDD); nome nao
vazio tem ate 50 caracteres; sexo aceita apenas `Feminino` ou `Masculino`, com
essas letras maiusculas e minusculas; data usa `dd/MM/yyyy`; status
aceita somente `ATIVO` ou `INATIVO`, sem distinguir maiusculas de minusculas;
no filtro de consulta, espacos nas extremidades sao ignorados. O status e
armazenado em maiusculas. Campos desconhecidos sao rejeitados.
Cadastros existentes e operacoes pendentes anteriores mantem seus valores originais.
Requisicoes invalidas retornam 400 `DADOS_INVALIDOS`. `id` e `dataCriacao` sao
gerados pelo banco. CPF duplicado inclui cliente inativo e e protegido pela
constraint unica, inclusive em concorrencia.

## Consistencia, falhas e seguranca

O registro da operacao e seu payload cifrado constituem uma outbox transacional.
Um publicador reenvia eventos pendentes ao Kafka. A chave contem somente o UUID
aleatorio da operacao; o evento completo e cifrado e autenticado com AES-256-GCM,
usando o UUID como contexto. O payload da requisicao tambem permanece cifrado
dentro do evento; nao ha CPF nem dados pessoais em claro na chave ou no valor.
O consumidor autentica o evento e verifica seus dados contra a operacao pendente
persistida antes de aplica-la. O consumidor bloqueia a operacao
no PostgreSQL e grava cliente, resultado e nova geracao de cache na **mesma
transacao**. Reentregas e replicas concorrentes nao reaplicam uma operacao
concluida. Isto nao e exactly-once no Kafka nem deduplicacao de requisicoes HTTP
distintas; operacoes diferentes, inclusive atualizacoes do mesmo cliente, nao
tem garantia de ordem. Aguarde a conclusao de uma antes de enviar a proxima quando
a ordem importar. O payload usa AES-256-GCM com nonce aleatorio e autenticacao vinculada
ao ID; e removido do PostgreSQL ao concluir a operacao. Eventos cifrados podem
permanecer no Kafka conforme a retencao configurada; limitar a retencao e acesso.
Erros tecnicos deixam `PENDING` para
reprocessamento; monitore pendencias e disponibilidade. Nao ha prazo maximo,
DLQ nem expurgo automatico das operacoes.

Se a confirmacao do commit da submissao falhar, 503 `CONFIRMACAO_INCERTA`
inclui `operationId` e `consulta`. Consulte com o mesmo usuario; nao repita
cegamente. 404 nao prova que uma transacao ainda em andamento nao sera confirmada.
Se a conexao HTTP cair antes da resposta, o cliente pode nao receber o ID; nao ha
chave de idempotencia HTTP, portanto reconcilie antes de reenviar. Uma falha
PostgreSQL em leitura retorna 503 `BANCO_INDISPONIVEL`.

As requisicoes HTTP a `/customers` geram registros em `customer_http_audit`,
com `recordType`, `eventType`, `userId` do JWT validado, `timestamp`, `route`
padronizada, `statusCode`, `status` e mensagem generica em caso de erro.
Create e update aceitos tambem incluem `operationId`. Em 401 o usuario pode ser
ausente e a rota pode ser desconhecida. Se a cadeia HTTP terminar com excecao
antes de confirmar o status, o registro usa `HTTP_FAILURE` e nao inventa
`statusCode`. O registro HTTP e de melhor esforco: falha do MongoDB gera aviso
no container, nao altera a resposta nem tem reprocessamento. A tentativa de
gravacao e sincrona e pode aumentar a latencia.

O resultado final de create/update e outro registro, em `customer_audit`, com
`recordType=OPERATION_RESULT`, `operationId`, usuario, rota, instante de
conclusao, `status` e codigo/mensagem generica em caso de falha. Nao possui
`statusCode`, pois nao e uma segunda resposta HTTP. Ele e reconciliado
assincronamente por ID deterministico, com `ACKNOWLEDGED`; falhas/confirmacoes
incertas sao repetidas, sem transacao distribuida. Operacoes que falharam antes
da mudanca nao sao reprocessadas automaticamente para auditoria.

A auditoria de leitura anterior permanece: a leitura exige gravacao Mongo
confirmada e falha retorna 503 `AUDITORIA_INDISPONIVEL` com
`gravacaoConfirmada=false`. Nenhuma auditoria registra CPF, token ou corpo.
Restrinja acesso e defina retencao para ambas as colecoes, pois `userId` identifica
o usuario ou cliente autenticado.

O Redis armazena paginas de listagem e consultas por CPF em entradas separadas,
cifradas e autenticadas com AES-GCM, por ate cinco minutos. O CPF nao aparece em
claro nas chaves: usa-se HMAC com chave derivada da chave do servico. Clientes
nao encontrados nao sao armazenados; a consulta de status de operacao continua
no PostgreSQL. A auditoria de consultas e realizada mesmo quando ha cache hit.
A geracao vem do PostgreSQL antes e depois da leitura e muda na mesma transacao da escrita,
impedindo que um preenchimento concorrente ou outra instancia sirva cache antigo
apos a escrita confirmada. Redis indisponivel ou valor adulterado resulta em
leitura no PostgreSQL; PostgreSQL indisponivel nao usa cache antigo. Escritas
externas a este servico **devem** incrementar `customer_cache_generation` na
mesma transacao. Ao restaurar banco, reutilizar Redis com outro banco/ambiente ou
redefinir geracao, limpe as chaves `customer:list:v1:*`, `customer:page:v1:*`
e `customer:cpf:v1:*`, ou use uma instancia/
banco Redis isolado (`SPRING_DATA_REDIS_DATABASE`) para evitar colisoes.

## Testes

`mvn -f customer-service\pom.xml test` executa testes locais. O teste opcional
com PostgreSQL, MongoDB e Redis reais usa Docker Desktop iniciado (daemon acessivel),
Java 17+, Maven e PowerShell. Na raiz do projeto execute
`.\customer-service\run-real-databases-test.ps1`. O script cria bancos isolados
em containers com portas locais e credenciais aleatorias, aplica o esquema
auxiliar duas vezes para verificar idempotencia e remove os containers ao final.
Precisa poder obter as imagens `postgres:16-alpine`, `mongo:latest` e `redis:7.4-alpine`.

O teste verifica o ciclo de vida, auditoria, concorrencia e reentrega diretamente
no processador e verifica as consultas em cache; o produtor Kafka e mock e o consumidor
Kafka esta desabilitado. Nao substitui teste ponta a ponta
com Kafka, Redis e multiplas replicas reais. Executar manualmente
`CustomerRealDatabasesTest` com `-Dcustomer.integration=true` exige definir
`CUSTOMER_TEST_JDBC_URL`, `CUSTOMER_TEST_PG_USER`, `CUSTOMER_TEST_PG_PASSWORD`
e `CUSTOMER_TEST_MONGO_URI` e `CUSTOMER_TEST_REDIS_PORT` apontando para servicos
**vazios e dedicados** (Redis em localhost);
eles precisam conter previamente `customers` e o esquema auxiliar. O teste grava
dados e nao limpa bancos fornecidos manualmente. Sem a propriedade, ele e ignorado.
