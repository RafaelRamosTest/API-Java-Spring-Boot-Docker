# Activity Service API 🚀

Uma API robusta desenvolvida em Java com Spring Boot utilizando arquitetura orientada a eventos (EDA). 
O ecossistema gerencia o registro e monitoramento de atividades integrado ao Apache Kafka e persistência 
poliglota utilizando MongoDB local corporativo/físico fora do ecossistema de containers do Docker.

---

## 🛠️ Tecnologias Utilizadas

* **Java 17** & **Spring Boot 3.x**
* **Spring Security 6** (Autenticação Stateless baseada em JWT do Auth0)
* **Spring Boot Actuator** (saúde e métricas da aplicação)
* **Apache Kafka** (Zookeeper + Kafka Broker para comunicação assíncrona)
* **MongoDB** (Banco de dados NoSQL executado nativamente na máquina hospedeira)
* **PostgreSQL** (banco local para clientes, independente do `activity-service`)
* **Jackson Datatype JSR310** (Serialização avançada de tipos temporais do Java 8)
* **Docker & Docker Compose** (Orquestração simplificada de infraestrutura)

---

## Configuração do Auth0

Não mantenha credenciais reais em arquivos versionados. Para executar com Docker Compose, copie o 
modelo para `.env` na raiz do projeto e preencha as quatro variáveis com os dados do seu tenant:

```powershell
Copy-Item .env.example .env
```

Edite `.env` e preencha `AUTH0_DOMAIN`, `AUTH0_CLIENT_ID`, `AUTH0_CLIENT_SECRET` e `AUTH0_AUDIENCE`. O arquivo `.env` é ignorado pelo Git, enquanto `.env.example` contém apenas as variáveis esperadas. O Compose interrompe a inicialização se alguma delas estiver vazia.

Ao executar a aplicação diretamente pela IDE ou pelo Maven, o Spring Boot não carrega `.env` automaticamente. Configure as mesmas quatro variáveis no ambiente de execução da IDE ou no terminal antes de iniciar a aplicação. Não compartilhe nem versione o `.env`.

Os JWTs das rotas protegidas devem ter a audiência `AUTH0_AUDIENCE`, além do emissor e
validade esperados. Um token de outra audiência é rejeitado com HTTP 401.
`POST /auth/token` só existe quando `local` é o único perfil ativo; o perfil não é ativado
automaticamente. Para desenvolvimento pela IDE ou Maven, defina explicitamente
`SPRING_PROFILES_ACTIVE=local`. Nesse perfil, a aplicação escuta por padrão somente em
`127.0.0.1`. Não exponha essa rota ou o processo local em redes compartilhadas: ela entrega
um token das credenciais da aplicação, não de uma pessoa. Fora desse perfil, os clientes
precisam obter seus próprios tokens do Auth0 usando o fluxo apropriado.

Se credenciais reais já foram versionadas ou compartilhadas, revogue-as e gere novas no Auth0. Removê-las dos arquivos atuais não apaga versões anteriores do histórico Git.

### Proteção dos títulos

Configure também `ACTIVITY_ENCRYPTION_KEY` com uma chave aleatória de 32 bytes codificada em Base64,
no `.env` do Compose ou no ambiente da IDE. Por exemplo, no PowerShell:

```powershell
$bytes = New-Object byte[] 32
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
[Convert]::ToBase64String($bytes)
```

Configure também `CUSTOMER_ENCRYPTION_KEY` com outra chave exclusiva para os dados de
clientes. Gere uma chave independente usando o mesmo procedimento e não reutilize a
chave de atividades. Consulte [customer-service/README.md](customer-service/README.md)
para os requisitos de armazenamento e configuração.

Armazene a chave em um gerenciador de segredos e mantenha uma cópia segura. Todas as instâncias
que compartilham Kafka e MongoDB devem usar a mesma chave; nunca a versione. Sem ela a aplicação
não inicia e, se ela for perdida ou substituída, os títulos existentes não poderão ser lidos.
Rotacionar a chave exige um procedimento de recriptografia, ainda não implementado.

O título de novas escritas é criptografado com AES-256-GCM antes de chegar ao tópico de atividades,
e salvo em `encryptedTitle` no MongoDB. O cliente continua recebendo `title` após autorização.
Consultas também leem os registros antigos em texto puro; ao atualizar um desses registros, seu
título é criptografado. Mensagens antigas ainda pendentes são criptografadas ao serem processadas,
mas cópias antigas no Kafka, DLT, MongoDB, logs e backups não são removidas por essa alteração.
Os demais campos não são criptografados. Configure também TLS e controle de acesso para Kafka,
MongoDB e conexões da API: a criptografia do título não protege metadados nem substitui essas medidas.
O formato dos eventos de escrita mudou: atualize produtores e consumidores de forma coordenada,
sem deixar consumidores antigos processarem novos eventos.

---

## 📐 Arquitetura e Fluxo de Dados

### Monitoramento com Actuator

O Actuator expõe apenas `health` e `metrics` na porta da aplicação (8082):

* `GET /actuator/health` é público e retorna o estado geral, sem detalhes das dependências.
  Uma dependência indisponível pode fazer a resposta retornar HTTP 503.
* `GET /actuator/metrics` e `GET /actuator/metrics/{nome}` exigem um JWT válido com
  `monitoring` no claim `scope` ou `scp` e a audiência configurada em `AUTH0_AUDIENCE`.
  Um token válido sem essa permissão recebe HTTP 403; audiência inválida retorna HTTP 401.

Exemplos de métricas são `jvm.memory.used` e `http.server.requests`; a última apresenta
contagem e tempos agregados, normalmente em segundos, após receber requisições HTTP. Para
consultá-las, configure o escopo `monitoring` na API do Auth0 e emita um token para o público
da API contendo esse escopo. Use um cliente Auth0 separado para monitoramento e não conceda
esse escopo ao cliente configurado para `/auth/token`, pois essa rota é pública. Configure
também restrições de rede e TLS para o monitoramento.
O endpoint Prometheus não está habilitado nesta configuração.

### Logs e correlação

Os logs da aplicação usam níveis e campos estruturados no console. Cada requisição recebe um
`X-Correlation-ID` UUID: um UUID válido enviado pelo cliente é reutilizado; caso contrário, um
novo é gerado e retornado no mesmo cabeçalho da resposta. O método HTTP e a rota padronizada
integram o contexto, sem parâmetros de URL. Eventos publicados no Kafka propagam o identificador
no cabeçalho; mensagens antigas sem um identificador válido recebem um novo ao serem consumidas.
O contexto é removido ao terminar o processamento para evitar associação entre requisições.

Os logs operacionais evitam registrar tokens, payloads e identificadores de usuários diretamente.
Para erros HTTP 500, o handler registra a exceção e suas causas nos logs internos; suas mensagens
podem conter dados sensíveis. Logs de bibliotecas, dados de auditoria existentes e mensagens de DLT
podem ter políticas e conteúdo diferentes; configure acesso e retenção adequados para esses destinos.

### Respostas de erro

Erros HTTP usam o formato `status`, `error`, `message` e `correlationId`. Por exemplo:

```json
{
  "status": 404,
  "error": "Atividade não encontrada",
  "message": "A atividade solicitada não foi encontrada.",
  "correlationId": "e34662d3-52b0-4c0a-b534-52355426fa90"
}
```

Validação e corpo inválido retornam 400, recurso inexistente retorna 404, falhas identificadas
de dependências retornam 503 e falhas inesperadas retornam 500 sem expor mensagens internas.
Erros de autenticação e autorização seguem o mesmo formato com 401 ou 403, mantendo os cabeçalhos
Bearer do Spring Security. A auditoria de falhas de controladores é publicada uma vez; falhas
anteriores aos controladores, como autenticação, não produzem esse evento de auditoria.
Se a montagem, serialização ou publicação da auditoria falhar, o handler registra a falha e
preserva a resposta original, mas o evento pode ser perdido.
Clientes que dependiam das mensagens anteriores ou de códigos de falha externos devem se adaptar.

O log de conclusão HTTP inclui `durationMs`, o tempo em milissegundos gasto no processamento
pela cadeia do filtro, junto do status, método, rota normalizada e ID de correlação. Se uma
exceção escapar da cadeia, a duração também é registrada no log de falha, sem presumir o status
final. Os corpos de requisição e resposta não são incluídos nesse log.

### Simulação de erros no desenvolvimento

Quando a configuração `app.mock-error.enabled=true` estiver ativada, independentemente do perfil,
todos os endpoints dos controladores da aplicação aceitam o cabeçalho
`X-Mock-Error: 500` ou `X-Mock-Error: 503` e retorna a resposta correspondente pelo mesmo
tratamento global. As regras de autenticação permanecem: `/auth/token` só existe no perfil local e os endpoints
de atividades exigem token válido. A simulação ocorre antes da validação do corpo e da execução
do serviço, sem criar atividades nem solicitar tokens. O tratamento global ainda tenta
publicar um evento de auditoria no Kafka, portanto use apenas ambiente de desenvolvimento isolado.
Valores inválidos ou múltiplos retornam 400. Sem o cabeçalho, a operação segue o fluxo normal.
Para rotas sem endpoint correspondente ou com a opção desativada, o cabeçalho não simula erro. A opção é desativada
por padrão; nunca a habilite em produção, independentemente do perfil utilizado.

Para ativar temporariamente no Docker, na pasta do `docker-compose.yml`:

```powershell
$env:APP_MOCK_ERROR_ENABLED = "true"
docker compose up -d --build activity-service
```

Com um token válido em `$token`, por exemplo:

```powershell
curl.exe -i -X POST "http://localhost:8082/activities/create" `
  -H "Authorization: Bearer $token" -H "Content-Type: application/json" `
  -H "X-Mock-Error: 503" -d '{\"title\":\"Atividade\",\"completed\":false}'
```

Para desativar novamente, remova a variável do ambiente e recrie o container:

```powershell
Remove-Item Env:APP_MOCK_ERROR_ENABLED
docker compose up -d --force-recreate activity-service
```

Certifique-se também de que `APP_MOCK_ERROR_ENABLED` não esteja definida como `true` no
arquivo `.env` usado pelo Compose. Fora do Docker, configure essa variável no ambiente de execução.

A arquitetura do projeto divide-se em dois fluxos principais monitorados, ambos blindados pela camada de filtros do Spring Security e centralizados pelo uso de **Enums de Configuração** para isolar as Strings de infraestrutura das regras de negócio.

### 1. Fluxo de Criação (POST)
1. O cliente faz uma requisição HTTP POST autenticada para `/activities/create`.
2. O `ActivityController` valida o Token JWT e injeta os metadados do usuário logado (`@AuthenticationPrincipal`).
3. A `ActivityService` intercepta o dado, processa e dispara o payload estruturado para o tópico do Kafka definido no Enum (`KafkaConfigEnum.ATIVIDADES`).
4. O `ActivityConsumer` escuta a fila via expressão dinâmica e faz o descarregamento assíncrono do registro na coleção `activities` do MongoDB local (`host.docker.internal`).

### 2. Fluxo de Consulta e Auditoria (GET)
1. O cliente faz uma chamada HTTP GET para `/activities`.
2. A API consome os dados atualizados de um serviço externo via `RestTemplate`.
3. Antes de responder ao cliente, a Service registra metadados da operação, incluindo data/hora, usuário, rota padronizada, status e quantidade de resultados.
4. O evento é serializado e publicado no tópico de auditoria (`KafkaConfigEnum.LOGS`).
5. O consumidor salva os metadados na coleção `activity_logs`, sem copiar os resultados ou o conteúdo das atividades.

Logs de criação e atualização também registram apenas metadados e o ID da atividade. Na consulta
por ID, o identificador é registrado em `activityId` e a rota usa `/activities/{id}`. Mensagens
de erro de auditoria são genéricas. O identificador do usuário continua sendo dado pessoal e
deve ter acesso restrito.

Essa mudança não remove dados de logs já armazenados no MongoDB, Kafka, DLTs ou backups. Mensagens
antigas consumidas após a atualização têm os campos de conteúdo descartados antes da persistência.
Ainda é necessário definir e aplicar a retenção de auditoria nesses armazenamentos.

### Escritas assíncronas e consulta do resultado

`POST /activities/create` e `PUT /activities/update/{id}` mantêm HTTP 200 e retornam um JSON com
`id`, `message` e `operationId`. As mensagens indicam que o processamento está em andamento; a resposta inicial
não confirma que o consumidor já persistiu a alteração. A API só retorna essa resposta depois que
recebe confirmação do broker para o evento principal; falhas ou timeout nessa confirmação resultam
em erro HTTP, sem afirmar que a operação foi aceita. Se o Kafka não confirmar o envio, a resposta
503 inclui `operationId`: o resultado pode ser incerto mesmo quando o cliente recebe erro.
O ID da atividade é sempre gerado pelo servidor no cadastro.

Consulte `GET /operations/{operationId}` com um token do mesmo proprietário. Operações de outro
usuário ou inexistentes retornam 404. Cada alteração tem
um identificador próprio, mesmo quando várias alterações usam o mesmo ID de atividade. A resposta
inclui a atividade, o tipo da operação, datas e um dos estados:

* `PENDING`: operação registrada; ainda não há confirmação de conclusão. Esse estado é normal
  enquanto a operação está em processamento e exige investigação se permanecer por tempo excessivo.
* `UNCERTAIN`: uma falha impede afirmar se a operação foi aplicada.
* `PROCESSING_FAILED`: tentativas de processamento esgotadas e envio à DLT confirmado.
  Isso não garante ausência de efeitos no MongoDB. Um reprocessamento pode resultar em `COMPLETED`.
* `COMPLETED`: o consumidor confirmou a aplicação no MongoDB.

O status e a atividade são gravados separadamente, sem transação ou outbox; falhas podem deixar
uma operação pendente ou incerta mesmo depois da publicação ou da gravação. Para reconciliação,
um operador deve verificar logs, tópico de atividades, offsets, DLT e o marcador `operationId`
em `activities.appliedOperationIds`. A presença do marcador comprova que aquela escrita foi
aplicada; sua ausência, por si só, não prova que não será aplicada. Não reenvie eventos
automaticamente ou ajuste o estado sem confirmar o processamento e coordenar os consumidores.
Os registros de operação e marcadores não têm expiração automática. Os marcadores crescem a cada
alteração e podem atingir o limite de 16 MiB por documento do MongoDB; removê-los sem coordenar a
retenção e o replay pode permitir reaplicar eventos antigos. A solução requer planejamento antes
de uso em produção com muitas atualizações.

Em criação e atualização, `title` é obrigatório e deve ter de 5 a 15 caracteres, contendo
somente letras (inclusive acentuadas), números e espaços. Títulos inválidos retornam HTTP 400.
Essa regra se aplica a novas requisições e não altera atividades já persistidas.

Antes de criar ou atualizar, a API verifica títulos já persistidos no MongoDB de todos os usuários,
sem distinguir maiúsculas de minúsculas e normalizando caracteres Unicode para NFC. Um conflito
retorna HTTP 409, sem identificar o proprietário. Uma atualização pode manter o próprio título.
A verificação não consulta a API externa e não impede duplicatas causadas por requisições
simultâneas ou eventos Kafka ainda pendentes; tampouco corrige duplicatas antigas. Como os títulos
são criptografados com nonce aleatório, a verificação percorre e descriptografa os títulos
persistidos em lotes, o que pode se tornar lento conforme a base cresce.

Para consultar os dados da atividade, use `GET /activities/{id}` com o mesmo JWT e o `id` retornado.
O endpoint retorna a atividade quando ela já foi persistida ou HTTP 404 enquanto ainda não estiver
disponível. Na atualização, consulte o mesmo endpoint até que o registro apresente os valores enviados.
O ID retornado no cadastro também deve ser usado no caminho do endpoint de atualização.
As consultas internas (`GET /activities/all` e `GET /activities/{id}`) retornam somente atividades
pertencentes ao usuário autenticado. `GET /activities` continua consultando a API externa compartilhada,
que não oferece filtro por proprietário.

`GET /activities/all?page=0` retorna até 10 atividades por página, apenas do usuário autenticado.
A página começa em `0` (padrão quando omitida); valores negativos ou inválidos retornam HTTP 400.
O resultado é ordenado por data de criação decrescente e, em caso de empate, por ID decrescente.
`totalActivities` é a quantidade retornada na página e `totalElements` é o total de atividades
do usuário:

```json
{
  "totalActivities": 1,
  "activities": [
    { "id": "123", "title": "Exemplo", "completed": false }
  ],
  "page": 0,
  "size": 10,
  "totalPages": 1,
  "totalElements": 1
}
```

Uma página além da última retorna lista vazia e preserva o total de elementos. Clientes que
precisam de todas as atividades devem consultar as páginas seguintes até `totalPages`.

### Kafka: confirmação, reprocessamento e falhas

O produtor aguarda a confirmação do broker (`acks=all` e idempotência habilitada), com timeout
configurável em `app.kafka.producer.send-timeout`. Isso confirma a aceitação pelo Kafka, não a
persistência no MongoDB. O log da operação registra `ACCEPTED`, não sucesso definitivo; a leitura
por ID confirma que a atividade já está disponível após o consumo.

Os consumidores usam confirmação por registro e só avançam o offset após o processamento concluir.
Falhas são propagadas para o error handler: cada registro recebe até 3 tentativas adicionais, com
intervalo configurável, e depois é encaminhado para a DLT do tópico original (nome seguido de
`.DLT`; por padrão, `activities-topic.DLT` ou `activities-log-topic.DLT`). Se a publicação na DLT
falhar, o offset não é confirmado e o envio para
a DLT será tentado novamente. O operador deve inspecionar e corrigir a causa antes de reprocessar
mensagens da DLT.

Criações usam o ID do evento como chave idempotente: uma redelivery com mesmo ID e proprietário não
cria outro documento; um conflito de proprietário é tratado como falha e segue o retry/DLT. Updates
aplicam o mesmo payload ao mesmo documento e preservam seu proprietário. Os quatro tópicos (dois
principais e duas DLTs) são provisionados pelo serviço. `KAFKA_TOPIC_PARTITIONS` e
`KAFKA_TOPIC_REPLICAS` podem ajustar partições e réplicas; mantenha réplicas compatíveis com o número
de brokers disponíveis.

Os nomes e grupos podem ser configurados no ambiente local ou no `.env` do Compose:

| Variável | Propriedade | Padrão |
|---|---|---|
| `APP_KAFKA_TOPICS_ACTIVITIES` | `app.kafka.topics.activities` | `activities-topic` |
| `APP_KAFKA_TOPICS_LOGS` | `app.kafka.topics.logs` | `activities-log-topic` |
| `APP_KAFKA_CONSUMER_GROUPS_ACTIVITIES` | `app.kafka.consumer.groups.activities` | `activity-group` |
| `APP_KAFKA_CONSUMER_GROUPS_LOGS` | `app.kafka.consumer.groups.logs` | `activity-group` |
| `APP_KAFKA_PRODUCER_SEND_TIMEOUT` | `app.kafka.producer.send-timeout` | `10s` |
| `APP_KAFKA_CONSUMER_RETRY_INTERVAL` | `app.kafka.consumer.retry.interval` | `1000` ms |
| `APP_KAFKA_CONSUMER_RETRY_MAX_ATTEMPTS` | `app.kafka.consumer.retry.max-attempts` | `3` |
| `APP_KAFKA_CONSUMER_DLT_SEND_TIMEOUT` | `app.kafka.consumer.dlt.send-timeout` | `10s` |

O número de tentativas corresponde a retentativas adicionais; `0` desativa novas tentativas.
O timeout da DLT é um mínimo e também depende do timeout de entrega do produtor Kafka. Os tópicos
principais e suas DLTs devem ter nomes distintos e válidos; nomes, grupos, partições, réplicas e
tempos são validados na inicialização. Alterar um grupo ou tópico pode mudar quais mensagens serão
consumidas; planeje a migração de offsets e mensagens existentes.

Exemplo de resposta do cadastro:

```json
{
  "id": "atividade-id",
  "message": "Cadastro em andamento. Em alguns instantes será concluído e poderá consultar",
  "operationId": "identificador-da-operacao"
}
```

No endpoint de atualização, o campo `message` é `Atualização em andamento. Em alguns instantes será concluído e poderá consultar`.

---

## 📂 Estrutura de Pacotes Relevante

A distribuição de responsabilidades para o uso de Enums e infraestrutura segue o padrão abaixo:

```text
com.exemple.activity/
│
├── config/                  # Filtros de Segurança (JWT)
│   └── SecurityConfig.java
│
├── controller/              # Endpoints expostos expurgados de regras redundantes
│   └── ActivityController.java
│
├── enums/                   # Tipagem estática (Tópicos do Kafka e IDs de Grupo)
│   └── KafkaConfigEnum.java
│
├── model/                   # Modelos de dados persistidos no Mongo local
│   ├── Activity.java
│   └── ActivityLog.java
│
├── service/                 # Orquestração e integrações de atividades
│   ├── ActivityService.java
│   ├── ExternalActivityClient.java
│   └── ActivityKafkaPersistenceService.java
├── producer/                # Publicação de eventos Kafka
├── consumer/                # Consumo de eventos Kafka
└── repository/              # Spring Data MongoDB Repositories
```

## Como executar

As configurações comuns estão em `activity-service/src/main/resources/application.properties`,
incluído no JAR. Variáveis de ambiente podem sobrescrever essas propriedades. Configure as
credenciais do Auth0 e `ACTIVITY_ENCRYPTION_KEY` conforme as seções acima.

A URL consultada por `GET /activities` pode ser alterada com `ACTIVITY_EXTERNAL_URL`
(`app.external.activities.url`). O padrão é
`https://fakerestapi.azurewebsites.net/api/v1/Activities`; a aplicação exige uma URL HTTP ou HTTPS
válida na inicialização. No Docker Compose, a variável pode ser definida no `.env` ou no ambiente.
As consultas permitidas pelo Circuit Breaker acessam a API externa diretamente, sem usar o Redis.

As chamadas HTTP à API externa e ao Auth0 usam `RestTemplate` com tempo limite de conexão e de
leitura configuráveis, respectivamente, por `HTTP_CONNECT_TIMEOUT_MS` (padrão: `3000`) e
`HTTP_READ_TIMEOUT_MS` (padrão: `5000`). Os valores são em milissegundos e devem ser positivos.
O timeout de leitura limita o tempo de espera por dados, não a duração total da operação.
A resposta da API externa é limitada a 1 MiB (1.048.576 bytes) antes da conversão: se exceder
esse limite, a API retorna HTTP 503.

O Circuit Breaker com Resilience4j protege apenas a consulta à API externa de atividades, não o
Auth0. Por padrão, considera as últimas 10 chamadas e, após pelo menos 5, abre quando 50% ou mais
falham. Enquanto aberto, retorna HTTP 503 sem chamar a API externa. Após 30 segundos, permite
2 chamadas de teste; dependendo dos resultados, fecha ou abre novamente. Falhas de conexão,
timeout, respostas HTTP 5xx, HTTP 429 e respostas inválidas contam como falhas. Outros erros
HTTP 4xx continuam retornando 503 ao cliente, mas não entram no cálculo do circuito.

Os parâmetros podem ser alterados no ambiente local ou no `.env` do Compose:

| Variável | Padrão | Significado |
|---|---|---|
| `APP_EXTERNAL_CIRCUIT_BREAKER_SLIDING_WINDOW_SIZE` | `10` | Quantidade de chamadas consideradas |
| `APP_EXTERNAL_CIRCUIT_BREAKER_MINIMUM_CALLS` | `5` | Mínimo de chamadas para calcular falhas |
| `APP_EXTERNAL_CIRCUIT_BREAKER_FAILURE_RATE_THRESHOLD` | `50` | Percentual de falhas para abrir |
| `APP_EXTERNAL_CIRCUIT_BREAKER_OPEN_WAIT` | `30s` | Tempo de espera antes das chamadas de teste |
| `APP_EXTERNAL_CIRCUIT_BREAKER_HALF_OPEN_CALLS` | `2` | Chamadas permitidas na fase de teste |

O circuito é independente por processo e não limita chamadas simultâneas já iniciadas. A
transição para teste ocorre na próxima requisição após a espera; mudanças de estado são
registradas nos logs. Nenhum dado antigo é retornado como alternativa.

### Docker Compose

Na raiz do projeto, configure o `.env`, mantenha o MongoDB disponível na máquina hospedeira e
execute:

```powershell
mvn clean package
docker compose up -d --build
```

O Dockerfile copia o JAR gerado pelo Maven; é necessário executar `mvn clean package` novamente
após alterações no código antes de reconstruir a imagem. O Compose usa o perfil `docker`, define
`SERVER_PORT=8080`, `SPRING_KAFKA_BOOTSTRAP_SERVERS=kafka:29092` e
`SPRING_DATA_MONGODB_URI=mongodb://host.docker.internal:27017/activity_db`. A API fica acessível
na porta `8082` da máquina hospedeira, apenas em `127.0.0.1`. O MongoDB deve aceitar conexões provenientes do container.
O Compose também inicia o Redis e configura `SPRING_DATA_REDIS_HOST=redis` para o serviço.
O Redis é destinado somente ao desenvolvimento local: não possui autenticação ou TLS, sua porta
`6379` é publicada apenas em `127.0.0.1` e seus dados não são persistidos em volume. Outros
containers na mesma rede Docker também podem acessá-lo; não use essa configuração em produção.

Kafka e ZooKeeper usam os volumes nomeados `kafka-data`, `zookeeper-data` e
`zookeeper-log`. Eles preservam tópicos e metadados ao recriar os containers; não
execute `docker compose down -v` se precisar mantê-los. Esses volumes não substituem
backup ou replicação. Na primeira utilização dos volumes, dados armazenados apenas
nos containers anteriores não são migrados: crie novamente os tópicos necessários,
incluindo `customer-writes-v1` conforme o README do Customer.

O serviço de clientes usa o PostgreSQL instalado na máquina hospedeira; o `activity-service`
continua usando MongoDB. Configure `POSTGRES_JDBC_URL`, `POSTGRES_USER`, `POSTGRES_PASSWORD` e
`CUSTOMER_MONGODB_URI` no `.env`. No Compose, a URL JDBC deve usar `host.docker.internal`
em vez de `localhost`; na execução diretamente pela IDE ou Maven, use `localhost` quando os
bancos estiverem na própria máquina. O PostgreSQL e o MongoDB devem aceitar conexões vindas
do Docker: ajuste suas regras de escuta, acesso e firewall para a rede necessária, sem liberá-los
para todas as origens. Use credenciais individuais e TLS quando apropriado.

O serviço PostgreSQL opcional do Compose não é iniciado por padrão. Para usá-lo em vez do banco
instalado, execute `docker compose --profile docker-postgres up -d postgres`, configure
`POSTGRES_DB`, `POSTGRES_USER` e `POSTGRES_PASSWORD` e aponte `POSTGRES_JDBC_URL` para
`jdbc:postgresql://postgres:5432/<banco>`. Essa instância é separada da instalação local, usa
o volume `postgres-data` e pode disputar a porta 5432 com ela. A configuração das variáveis de
inicialização não altera usuários, senhas ou bancos de um volume já inicializado.

### API de clientes

O `customer-service` usa a tabela `customers` existente no PostgreSQL, sem criá-la ou alterá-la.
Ela deve conter as colunas `id`, `nome`, `cpf`, `data_nascimento`, `telefone`, `sexo`, `status`
e `data_criacao`, com `id` e `data_criacao` gerados pelo banco e uma restrição `UNIQUE` em
`cpf`. Consulte [customer-service/README.md](customer-service/README.md) para a configuração
adicional de infraestrutura e tabelas auxiliares. As operações exigem um JWT válido com
emissor e audiência do Auth0 configurados.
O acesso pelo gateway de customers usa `http://localhost:8083`:

| Método | Rota | Resultado |
|---|---|---|
| POST | `/customers` | Solicita a criação assíncrona de um cliente `ATIVO`. |
| PUT | `/customers/{id}` | Solicita a alteração assíncrona dos dados editáveis e do status. O CPF não pode ser alterado. |
| GET | `/customers` | Retorna 10 cadastros por pagina, com total e pagina. Use `?pagina=1` (padrao) e opcionalmente `&status=ATIVO` ou `&status=INATIVO` (sem distinguir maiusculas de minusculas). |
| POST | `/customers/consultas` | Consulta por CPF no corpo; retorna 200 para ativo, 409 para cadastro inativo ou 404 se não existir. |
| GET | `/customers/operations/{operationId}` | Consulta o resultado de uma operação solicitada pelo usuário autenticado. |

As escritas retornam um identificador de operação, não a confirmação de persistência no
PostgreSQL. Consulte a operação para acompanhar o resultado, inclusive erros como CPF
duplicado. Os dados de clientes continuam compartilhados entre usuários autenticados.
As consultas paginadas e por CPF usam caches Redis separados; em caso de falha do Redis,
consultam o PostgreSQL. A auditoria continua sendo registrada em cada consulta.

Todos os campos são obrigatórios: nome não vazio com até 50 caracteres; CPF e telefone com
exatamente 11 dígitos, informados como texto; data de nascimento em `dd/MM/aaaa`; e sexo
exatamente `Feminino` ou `Masculino`. A alteração recebe os mesmos campos, exceto CPF, mais `status`
(`ATIVO` ou `INATIVO`, sem distinguir maiúsculas de minúsculas). O cadastro não recebe `status`.
Por exemplo:

```json
{
  "nome": "Maria Exemplo",
  "cpf": "12345678901",
  "dataNascimento": "25/10/1990",
  "telefone": "11912345678",
  "sexo": "Feminino"
}
```

Para consultar, envie `{"cpf":"12345678901"}` a `/customers/consultas`. O CPF fica no
corpo, não na URL; não registre corpos de requisições com dados pessoais em proxies ou logs.
A API retorna 400 para dados inválidos. Os erros de cliente incluem `codigo` e `mensagem`.
Exemplo de consulta no PowerShell, com `$token` contendo o JWT:

```powershell
curl.exe -X POST "http://localhost:8083/customers/consultas" `
  -H "Authorization: Bearer $token" -H "Content-Type: application/json" `
  -d '{\"cpf\":\"12345678901\"}'
```

Consulte [customer-service/README.md](customer-service/README.md) para detalhes de
auditoria, consistência, falhas e execução.

### Limitação de requisições

O Compose usa gateways Nginx separados para activities (`8082`) e customers (`8083`),
sem publicar as portas HTTP dos serviços diretamente. Cada gateway depende somente do seu serviço.
Os gateways limitam cada endereço de origem a 10 requisições por minuto em `/auth/token` e
100 por minuto, separadamente, em `/activities` e `/customers` e suas subrotas. Os limites permitem rajadas e são repostos
gradualmente; ao ultrapassá-los, o gateway retorna HTTP 429 com `Retry-After` indicativo,
sem garantia de disponibilidade após a espera. No perfil
`docker`, `/auth/token` permanece indisponível. Ao executar a aplicação diretamente pela IDE
ou Maven, o gateway não é utilizado e seus limites não se aplicam.

Esta configuração é para desenvolvimento local: os contadores não são compartilhados entre
instâncias do gateway e outros containers da rede podem acessar o serviço diretamente. O
endereço IP observado pode ser compartilhado ou alterado pelo Docker Desktop ou por proxies;
o gateway ignora `X-Forwarded-For` enviado pelo cliente. Em produção, configure um gateway
confiável, proteção de rede, TLS e uma estratégia de contadores compartilhados. O Compose
também publica a porta de depuração `5005` apenas no localhost; desative a depuração
quando não estiver em uso e não use essa configuração em produção.

### Documentação Swagger

Com a aplicação em execução, acesse `http://localhost:8082/swagger-ui/index.html`. A especificação
OpenAPI em JSON está disponível em `http://localhost:8082/v3/api-docs`. A documentação é pública,
mas as rotas de atividades continuam exigindo autenticação.

Para testar uma atividade, obtenha um token do Auth0 (ou, apenas no perfil local,
com `POST /auth/token`), clique em **Authorize** na
interface e informe o valor do token JWT. Depois selecione o endpoint e use **Try it out**. O
token é enviado nas requisições como Bearer; o Spring Security continua responsável por validá-lo.
Antes de usar em produção, restrinja o acesso à documentação ou desative-a conforme a política
do ambiente (`springdoc.api-docs.enabled=false` e `springdoc.swagger-ui.enabled=false`).

### Contrato HTTP de atividades

`ActivityApiContractTest` verifica exemplos fixos de requisições e respostas da API de atividades,
incluindo autenticação, paginação, criação, atualização e erros. Os testes usam MockMvc com a
segurança e o tratamento HTTP da aplicação; serviço e decodificador JWT são simulados, sem
depender de Auth0, Kafka, MongoDB, Redis ou API externa. Para executar na raiz do projeto:

```powershell
mvn -pl activity-service "-Dtest=ActivityApiContractTest" test
```

É uma verificação do contrato pelo provedor, não um contrato negociado com consumidores nem um
teste das integrações externas. Ao alterar o formato público, revise os exemplos junto aos clientes.

### Integração contínua

O GitHub Actions compila o projeto com Java 17 e executa os testes Maven a cada push e pull
request, em jobs paralelos e independentes para `activity-service` e `customer-service`.
O workflow também executa testes HTTP isolados com dependências simuladas; o teste
opcional que exige um Redis externo não é ativado na CI. A execução não exige credenciais reais
do Auth0 nem serviços Docker. Para reproduzir cada job na raiz do projeto:

```powershell
mvn --batch-mode --no-transfer-progress -pl activity-service -am clean verify
mvn --batch-mode --no-transfer-progress -pl customer-service -am clean verify
```

### Cache das consultas

Os GETs de atividades internas usam Redis com validade de 24 horas e chaves isoladas por usuário.
Os títulos são armazenados criptografados no cache; a auditoria continua sendo publicada em cada
consulta, mesmo quando há um acerto no cache. Se o Redis estiver indisponível, a consulta usa
MongoDB e registra a falha no log.

Cada atividade persistida tem uma revisão própria no MongoDB. O cache de uma consulta por ID usa
essa revisão; após persistir uma atualização, a chave Redis da versão anterior daquele ID é
removida, sem remover as chaves das demais atividades. Após persistir um cadastro ou atualização,
o serviço também tenta remover a chave anterior que agrupa as páginas da lista do usuário. As
páginas usam uma revisão coletiva calculada a partir dos IDs e revisões persistidos, tornando
as entradas anteriores inacessíveis mesmo se a remoção falhar. A chave expira após 24 horas sem
gravar uma página nela. Uma leitura concorrente confere a revisão
novamente e tenta novamente se o MongoDB mudou; após cinco mudanças durante a mesma consulta, a API
responde 503 em vez de retornar um estado não confirmado. Cadastro não remove chaves de atividades existentes.

O GET externo consulta a API externa quando o Circuit Breaker permite. Chaves externas criadas por versões
anteriores deixam de ser usadas e expiram naturalmente em até 24 horas.
As consultas internas leem as revisões no MongoDB primário a cada consulta, inclusive
quando o Redis está indisponível; se a revisão não puder ser verificada, a consulta falha em vez de
servir dados potencialmente antigos. Chaves v1/v2 não são varridas nem removidas em massa e podem
expirar naturalmente em até 24 horas. Todos os processos que gravam atividades devem persistir uma
nova revisão junto com cada cadastro ou alteração. O projeto não possui operação de exclusão
implementada; uma eventual exclusão e recriação do mesmo ID deve gerar revisão nova.

Para validar a consistência das páginas, a API ainda consulta os IDs e revisões de todas as
atividades do usuário no MongoDB; a paginação limita os registros completos retornados, não essa
verificação de revisões.

### Execução local pela IDE ou Maven

Inicie o MongoDB, o Kafka e o Redis acessíveis pela máquina hospedeira. Com o `.env` do Compose
configurado, é possível iniciar Kafka, ZooKeeper e Redis com `docker compose up -d kafka redis`. O Kafka do
Compose está acessível na máquina hospedeira em `localhost:9092`, padrão do `application.properties`.
O Redis do Compose está disponível em `localhost:6379`, endereço padrão do Spring Boot.
Para outro servidor local, configure `REDIS_HOST` e `REDIS_PORT`. Os tempos limite de conexão e
operação podem ser ajustados por `REDIS_CONNECT_TIMEOUT` e `REDIS_TIMEOUT` (padrão: `2s`).
Para usar o mesmo banco `activity_db` do Compose, defina no ambiente da IDE ou do PowerShell:

```powershell
$env:SPRING_DATA_MONGODB_URI = "mongodb://localhost:27017/activity_db"
```

Para outro Kafka, configure também `SPRING_KAFKA_BOOTSTRAP_SERVERS` com o endereço acessível
pelo processo local. Defina as variáveis do Auth0 e `ACTIVITY_ENCRYPTION_KEY` no mesmo ambiente;
o Spring Boot não carrega o arquivo `.env` automaticamente. Na raiz do projeto, execute:

```powershell
$env:SPRING_PROFILES_ACTIVE = "local"
mvn -pl activity-service spring-boot:run
```

A aplicação local usa a porta `8082` por padrão; `SERVER_PORT` pode substituí-la. No MongoDB
Compass, conecte-se a `mongodb://localhost:27017/` e consulte as coleções `activities` e
`activity_logs` no banco configurado.