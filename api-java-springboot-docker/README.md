# Activity Service API 🚀

Uma API robusta desenvolvida em Java com Spring Boot utilizando arquitetura orientada a eventos (EDA). O ecossistema gerencia o registro e monitoramento de atividades integrado ao Apache Kafka e persistência poliglota utilizando MongoDB local corporativo/físico fora do ecossistema de containers do Docker.

---

## 🛠️ Tecnologias Utilizadas

* **Java 17** & **Spring Boot 3.x**
* **Spring Security 6** (Autenticação Stateless baseada em JWT do Auth0)
* **Apache Kafka** (Zookeeper + Kafka Broker para comunicação assíncrona)
* **MongoDB** (Banco de dados NoSQL executado nativamente na máquina hospedeira)
* **Jackson Datatype JSR310** (Serialização avançada de tipos temporais do Java 8)
* **Docker & Docker Compose** (Orquestração simplificada de infraestrutura)

---

## Configuração do Auth0

Não mantenha credenciais reais em arquivos versionados. Para executar com Docker Compose, copie o modelo para `.env` na raiz do projeto e preencha as quatro variáveis com os dados do seu tenant:

```powershell
Copy-Item .env.example .env
```

Edite `.env` e preencha `AUTH0_DOMAIN`, `AUTH0_CLIENT_ID`, `AUTH0_CLIENT_SECRET` e `AUTH0_AUDIENCE`. O arquivo `.env` é ignorado pelo Git, enquanto `.env.example` contém apenas as variáveis esperadas. O Compose interrompe a inicialização se alguma delas estiver vazia.

Ao executar a aplicação diretamente pela IDE ou pelo Maven, o Spring Boot não carrega `.env` automaticamente. Configure as mesmas quatro variáveis no ambiente de execução da IDE ou no terminal antes de iniciar a aplicação. Não compartilhe nem versione o `.env`.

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

### Logs e correlação

Os logs da aplicação usam níveis e campos estruturados no console. Cada requisição recebe um
`X-Correlation-ID` UUID: um UUID válido enviado pelo cliente é reutilizado; caso contrário, um
novo é gerado e retornado no mesmo cabeçalho da resposta. O método HTTP e a rota padronizada
integram o contexto, sem parâmetros de URL. Eventos publicados no Kafka propagam o identificador
no cabeçalho; mensagens antigas sem um identificador válido recebem um novo ao serem consumidas.
O contexto é removido ao terminar o processamento para evitar associação entre requisições.

Os logs operacionais adicionados não incluem tokens, payloads, identificadores de usuários ou
mensagens de exceção. Logs de bibliotecas, dados de auditoria existentes e mensagens de DLT podem
ter políticas e conteúdo diferentes; configure acesso e retenção adequados para esses destinos.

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
Clientes que dependiam das mensagens anteriores ou de códigos de falha externos devem se adaptar.

### Simulação de erros no desenvolvimento

Quando a configuração `app.mock-error.enabled=true` estiver ativada, independentemente do perfil,
todos os endpoints dos controladores da aplicação aceitam o cabeçalho
`X-Mock-Error: 500` ou `X-Mock-Error: 503` e retorna a resposta correspondente pelo mesmo
tratamento global. As regras de autenticação permanecem: `/auth/token` é público e os endpoints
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
  -H "X-Mock-Error: 503" -d '{\"title\":\"Atividade exemplo\",\"completed\":false}'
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
`id` e `message`. As mensagens indicam que o processamento está em andamento; a resposta inicial
não confirma que o consumidor já persistiu a alteração. A API só retorna essa resposta depois que
recebe confirmação do broker para o evento principal; falhas ou timeout nessa confirmação resultam
em erro HTTP, sem afirmar que a operação foi aceita.
O ID da atividade é sempre gerado pelo servidor no cadastro.

Para verificar o resultado, consulte `GET /activities/{id}` com o mesmo JWT e o `id` retornado.
O endpoint retorna a atividade quando ela já foi persistida ou HTTP 404 enquanto ainda não estiver
disponível. Na atualização, consulte o mesmo endpoint até que o registro apresente os valores enviados.
O ID retornado no cadastro também deve ser usado no caminho do endpoint de atualização.
As consultas internas (`GET /activities/all` e `GET /activities/{id}`) retornam somente atividades
pertencentes ao usuário autenticado. `GET /activities` continua consultando a API externa compartilhada,
que não oferece filtro por proprietário.

`GET /activities/all` retorna um objeto com `totalActivities` e a lista `activities`. O total
corresponde ao número de atividades retornadas para o usuário autenticado:

```json
{
  "totalActivities": 1,
  "activities": [
    { "id": "123", "title": "Exemplo", "completed": false }
  ]
}
```

Quando não houver atividades, o total será `0` e a lista estará vazia. Essa resposta substitui
o array retornado anteriormente; clientes desse endpoint devem ser atualizados para ler `activities`.

### Kafka: confirmação, reprocessamento e falhas

O produtor aguarda a confirmação do broker (`acks=all` e idempotência habilitada), com timeout
configurável em `app.kafka.producer.send-timeout`. Isso confirma a aceitação pelo Kafka, não a
persistência no MongoDB. O log da operação registra `ACCEPTED`, não sucesso definitivo; a leitura
por ID confirma que a atividade já está disponível após o consumo.

Os consumidores usam confirmação por registro e só avançam o offset após o processamento concluir.
Falhas são propagadas para o error handler: cada registro recebe até 3 tentativas adicionais, com
intervalo configurável, e depois é encaminhado para `activities-topic.DLT` ou
`activities-log-topic.DLT`. Se a publicação na DLT falhar, o offset não é confirmado e o envio para
a DLT será tentado novamente. O operador deve inspecionar e corrigir a causa antes de reprocessar
mensagens da DLT.

Criações usam o ID do evento como chave idempotente: uma redelivery com mesmo ID e proprietário não
cria outro documento; um conflito de proprietário é tratado como falha e segue o retry/DLT. Updates
aplicam o mesmo payload ao mesmo documento e preservam seu proprietário. Os quatro tópicos (dois
principais e duas DLTs) são provisionados pelo serviço. `KAFKA_TOPIC_PARTITIONS` e
`KAFKA_TOPIC_REPLICAS` podem ajustar partições e réplicas; mantenha réplicas compatíveis com o número
de brokers disponíveis.

Exemplo de resposta do cadastro:

```json
{
  "id": "atividade-id",
  "message": "Cadastro em andamento. Em alguns instantes será concluído e poderá consultar"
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
├── service/                 # Camada de negócios, Produtores e Consumidores
│   ├── ActivityService.java
│   ├── ActivityProducer.java
│   └── ActivityConsumer.java
└── repository/              # Spring Data MongoDB Repositories
🚀 Como Executar o ProjetoPré-requisitosTer o Docker e Docker Compose instalados na máquina.Ter o MongoDB instalado localmente na máquina hospedeira rodando na porta padrão 27017.1. Configurando as Variáveis de Ambiente (application.yml)Certifique-se de que a URI do MongoDB aponta para o gateway do Docker (host.docker.internal no Windows/Mac ou o IP da ponte no Linux) para furar o isolamento do container e salvar na sua máquina física:YAMLspring:
  data:
    mongodb:
      uri: mongodb://host.docker.internal:27017/activity_db
2. Subindo a Infraestrutura com Build LimpoComo o projeto utiliza bibliotecas específicas de tempo do Java 8 para o Jackson no Kafka, limpe os caches de imagens anteriores do Docker para compilar o Maven de forma íntegra:Bash# Derruba os containers limpando volumes antigos
docker compose down -v

# Compila a aplicação ignorando caches de builds anteriores
docker compose build --no-cache activity-service

# Sobe os serviços em segundo plano (API + Kafka + Zookeeper)
docker compose up -d
📡 Endpoints DisponíveisTipoEndpointDescriçãoProteçãoPOST/activities/createCria e publica uma nova atividade individualRequer JWT válidoGET/activitiesConsulta todas as atividades da API externa e gera log de auditoriaRequer JWT válido🔍 Monitoramento dos Dados (MongoDB Compass)Para visualizar as suas coleções povoadas em tempo real direto da sua máquina local:Abra o MongoDB Compass.Conecte-se à string padrão local do seu sistema operacional:Plaintextmongodb://localhost:27017/
Navegue até o banco de dados activity_db.Monitore as coleções separadas:activities: Armazena registros individuais gerados pelo POST.activity_logs: Armazena metadados de auditoria das operações.