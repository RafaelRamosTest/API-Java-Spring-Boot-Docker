# Análise técnica do projeto

## Visão geral

O projeto implementa uma API em Java 17 com Spring Boot, organizada em camadas e integrada a Auth0, Kafka e MongoDB. Há separação entre endpoints, serviços, repositórios, DTOs e modelos persistidos, o que oferece uma base razoável para evolução.

Esta análise cobre as classes Java do serviço e as configurações diretamente relacionadas. Os pontos mais importantes são a gestão de credenciais, a exposição de um token por endpoint público, a inconsistência dos tipos de ID e a falta de confirmação confiável do processamento assíncrono.

## Responsabilidade de cada classe

### Inicialização e configuração

| Classe | O que faz |
|---|---|
| `ActivityApplication` | Inicializa a aplicação Spring Boot e ativa o suporte a cache. Não foi identificado uso efetivo de cache no código analisado. |
| `Auth0Config` | Registra um `RestTemplate` e solicita um token ao Auth0 durante a inicialização, expondo o token como bean. |
| `KafkaTopicConfig` | Declara o tópico Kafka de atividades com uma partição e uma réplica. |
| `SecurityConfig` | Permite acesso a `/auth/token`, exige autenticação nas outras rotas e configura a validação de JWT pelo Spring Security. |
| `KafkaConfigEnum` | Centraliza nomes dos tópicos e grupos Kafka, além de uma descrição para cada fluxo. |

### Controllers

| Classe | O que faz |
|---|---|
| `ActivityController` | Expõe endpoints para consultar atividades externas e internas, criar uma atividade e atualizar uma atividade. Obtém o usuário a partir do JWT e registra método/rota para auditoria. |
| `AuthController` | Expõe `/auth/token` e devolve um access token obtido pelo serviço de Auth0. |

### Serviços e integrações

| Classe | O que faz |
|---|---|
| `ActivityService` | Orquestra consultas à API externa e ao MongoDB, publicação de eventos e operações de persistência invocadas pelos consumidores Kafka. |
| `Auth0ClientService` | Faz uma solicitação client credentials ao Auth0 e extrai o access token da resposta. |
| `ActivityEventPublisher` | Constrói eventos de domínio de criação e atualização e os encaminha ao produtor Kafka. |
| `ActivityProducer` | Serializa eventos como JSON e os envia ao tópico Kafka selecionado. |
| `AuditLogPublisher` | Cria e publica eventos de auditoria de sucesso e erro. |
| `ActivityConsumer` | Consome eventos de atividades e logs, converte seus payloads e solicita a persistência no MongoDB. |

### Persistência

| Classe | O que faz |
|---|---|
| `ActivityRepository` | Repositório Spring Data MongoDB para consultar e persistir atividades. |
| `ActivityLogRepository` | Repositório Spring Data MongoDB para consultar e persistir logs de auditoria. |
| `Activity` | Documento MongoDB de atividades, com título, estado, usuário, tipo de evento e datas. |
| `ActivityLog` | Documento MongoDB de auditoria, com rota, usuário, status, erro, payload e dados de consulta. |

### DTOs e mapeamento

| Classe | O que faz |
|---|---|
| `ActivityCreateRequest` | DTO para criação; declara título obrigatório e estado obrigatório, além de aceitar um ID opcional. |
| `ActivityUpdateRequest` | DTO para atualização parcial, com título e estado opcionais. |
| `ActivityDTO` | DTO genérico de atividade com ID, nome e descrição; aparenta não ser usado pelo fluxo atual. |
| `ActivityEvent` | Envelope Kafka com tipo de evento, ID, usuário e payload. |
| `ActivityResponseExternal` | Representa a resposta da API externa de atividades. |
| `ActivityResponseInternal` | Representa a resposta das atividades armazenadas localmente. |
| `TokenRequest` | DTO de usuário e senha; aparenta não ser usado no fluxo atual de autenticação. |
| `ActivityMapper` | Converte eventos e DTOs em entidades e respostas e aplica atualizações parciais às entidades existentes. |

### Tratamento de erros e utilitários

| Classe | O que faz |
|---|---|
| `GlobalExceptionHandler` | Converte erros de validação, indisponibilidade e exceções genéricas em respostas HTTP; também tenta publicar logs no Kafka. |
| `ActivityExceptionHandler` | Converte `IllegalArgumentException` em HTTP 400 e erro 404 do cliente HTTP em HTTP 404. |
| `JwtUtil` | Gera JWTs HS256 com uma chave definida no código; aparenta não integrar-se à autenticação atual baseada no Auth0. |

## Boas práticas observadas

- Há separação básica de responsabilidades entre controllers, serviços, repositórios, DTOs e modelos.
- A aplicação usa injeção de dependência do Spring e, em vários pontos, construtores para receber dependências.
- Os DTOs de entrada e saída evitam expor diretamente as entidades MongoDB pela API.
- O `ActivityMapper` centraliza conversões e usa MapStruct para reduzir código repetitivo.
- Os DTOs usam validação Jakarta, embora seja necessário ativá-la nos endpoints com `@Valid`.
- Os tópicos Kafka são referenciados por uma enumeração em parte da implementação.

## Problemas prioritários e melhorias

### 1. Credenciais e autenticação

Mantenha as credenciais do Auth0 fora dos arquivos versionados. Para executar com Docker Compose, copie
`.env.example` para `.env` na raiz do projeto e preencha os valores reais; o `.env` é ignorado pelo Git.
O arquivo `.env.example` deve conter somente nomes de variáveis e valores demonstrativos, nunca segredos.
Ao executar a aplicação diretamente pela IDE ou pelo Maven, configure as mesmas variáveis no ambiente
do processo, pois o Spring Boot não carrega `.env` automaticamente. Se credenciais reais já foram
versionadas ou compartilhadas, revogue-as e gere novas no Auth0; removê-las dos arquivos atuais não
apaga o histórico do Git.

O endpoint `/auth/token` está liberado sem autenticação e devolve um token de máquina do Auth0. Isso pode
permitir que qualquer chamador obtenha credenciais para a API. Evite expor esse fluxo publicamente; se for
necessário, restrinja rigorosamente quem pode invocá-lo e não devolva tokens de client credentials a
clientes não confiáveis.

`Auth0Config` e `Auth0ClientService` implementam solicitações de token por caminhos distintos. Além da
duplicidade, a chamada durante a inicialização pode falhar e impedir o início da aplicação, mesmo que o
bean não seja usado. Mantenha uma única estratégia e solicite tokens no momento apropriado.

`JwtUtil` contém uma chave fixa no código e parece ser legado. Se ainda estiver em uso, a chave precisa
ser externa e forte; se não estiver, remova a classe e suas dependências associadas após confirmar que
não há consumidores.

### 2. Tipos e identidade das atividades

O identificador da entidade `Activity` é `String`, mas `ActivityRepository` declara `MongoRepository<Activity, Long>`. Há também conversões para `Long` na busca por ID e respostas que declaram `Long`, enquanto eventos e outros DTOs usam `String`.

Padronize o identificador como `String` em entidade, repositório, DTOs e eventos — ou escolha outro tipo e use-o consistentemente. Isso evita erros de conversão e incompatibilidade com o `_id` armazenado no MongoDB.

### 3. Validação e respostas HTTP

Os endpoints recebem corpos com `@RequestBody`, mas não usam `@Valid`; portanto, restrições como `@NotBlank`, `@NotNull` e `@Size` não são aplicadas automaticamente.

Adicione `@Valid` nos corpos de criação e atualização. Revise também a mensagem de validação de `ActivityUpdateRequest`: ela descreve um mínimo de 1 caractere, mas a anotação define mínimo de 5. Considere validar espaços em branco e limites de tamanho também no DTO de criação.

As operações de escrita publicam mensagens e respondem antes de confirmar que o Kafka e o consumidor persistiram os dados. Use uma resposta adequada ao processamento assíncrono, como HTTP 202, e documente como o cliente pode consultar o resultado.

### 4. Autorização e escopo dos dados

`listAllActivitiesInternal` consulta todas as atividades sem filtrar pelo `userId`. Se os registros forem privados por usuário, um usuário autenticado poderá obter dados de outros usuários. Implemente filtro de propriedade nas consultas e também valide a propriedade no fluxo de atualização.

Avalie se a consulta externa deve ser limitada ao contexto do usuário. Não confie em um `userId` vindo de headers ou do corpo quando o JWT pode ser a fonte confiável de identidade.

### 5. Kafka e confiabilidade

`ActivityProducer` chama `KafkaTemplate.send` sem observar o resultado assíncrono. A aplicação pode considerar a publicação concluída antes de saber se o broker aceitou a mensagem.

Nos consumidores, exceções são capturadas e não propagadas. Dependendo da configuração de acknowledgment, uma mensagem com falha pode não ser reprocessada. Defina uma estratégia explícita de confirmação, retry com limites, idempotência e dead-letter topic.

O tópico de logs é usado, mas `KafkaTopicConfig` declara apenas o tópico de atividades. Garanta que ambos os tópicos sejam provisionados de forma previsível, com configurações adequadas ao ambiente.

Como o endpoint não espera a conclusão do consumidor, evite registrar como sucesso definitivo uma operação cuja persistência ainda pode falhar. Separe claramente “evento aceito para processamento” de “operação concluída”.

### 6. Auditoria, logging e tratamento de erros

`ActivityLog` pode armazenar o payload inteiro e listas completas de resultados externos ou internos. Isso aumenta o volume de mensagens/documentos e pode armazenar dados pessoais ou sensíveis. Registre apenas os metadados necessários e defina retenção para auditoria.

As classes usam `System.out`, `System.err` e `printStackTrace()` em vez do sistema de logging da aplicação. Use logging estruturado com níveis, contexto da requisição e identificador de correlação, evitando incluir tokens ou dados sensíveis.

`GlobalExceptionHandler` e `ActivityExceptionHandler` têm responsabilidades sobrepostas. Centralize o tratamento em um único `@RestControllerAdvice`, usando respostas consistentes e específicas para validação, não encontrado, indisponibilidade e falhas internas.

O handler global envia `ex.getMessage()` ao cliente em erros 500, o que pode revelar detalhes internos. Retorne uma mensagem genérica ao cliente e mantenha detalhes técnicos apenas nos logs internos.

O método `publishErrorLog` do handler captura qualquer exceção e só imprime uma mensagem. Evite esconder falhas de auditoria silenciosamente: registre-as com logger e defina se uma falha de auditoria deve ou não afetar a resposta principal.

### 7. Configuração e dependências

O arquivo de propriedades do serviço está nomeado `aplication.properties`, em vez de `application.properties`. Corrija o nome se esse arquivo deve ser carregado pelo Spring Boot.

Os arquivos YAML da raiz não são copiados explicitamente pelo `Dockerfile` para dentro da imagem/JAR. A execução parece depender principalmente de variáveis de ambiente; deixe essa estratégia clara e consistente para ambientes local e Docker.

Use um `.env` local ignorado pelo Git para configurar o Compose. Não coloque credenciais no `.env.example`; mantenha nele apenas nomes de variáveis e valores demonstrativos.

Verifique se o starter Redis, a ativação de cache e as dependências JWT/JJWT são realmente necessários. Remova dependências e código legado apenas após confirmar que não há uso indireto.

### 8. Estrutura e manutenção

`ActivityService` reúne chamadas HTTP, publicação de eventos, auditoria e operações de persistência dos consumidores. Considere separar responsabilidades — por exemplo, integração externa e persistência de eventos — quando isso melhorar os testes e a clareza sem criar abstrações desnecessárias.

Substitua URL externa fixa, nomes de tópicos e outros parâmetros de ambiente por propriedades configuráveis e validadas na inicialização.

Inclua paginação na consulta local, limites explícitos na consulta externa e timeouts para chamadas HTTP. Considere `WebClient` ou configurar `RestTemplate` com timeout e tratamento apropriado.

Revise comentários antigos, comentários que repetem o nome das anotações e blocos de código comentados, removendo-os quando não tiverem valor histórico ou operacional.

## Roteiro sugerido de evolução

1. Remover credenciais do código/configuração versionada e rotacioná-las; revisar a exposição do endpoint de token.
2. Padronizar o tipo de ID e corrigir as consultas do MongoDB.
3. Aplicar `@Valid`, corrigir mensagens e completar as regras de validação.
4. Garantir isolamento dos dados por usuário em consultas e atualizações.
5. Definir o contrato assíncrono HTTP/Kafka, observação de confirmações, retry, idempotência e dead-letter topic.
6. Consolidar tratamento de exceções e logging estruturado; limitar e proteger dados de auditoria.
7. Corrigir e consolidar configurações por ambiente, tópicos Kafka e dependências.
8. Adicionar testes para serviços, mapeadores, validação, autorização e consumidores Kafka.

## Testes

Não foram encontrados arquivos de teste Java no projeto. Recomenda-se começar por testes unitários de `ActivityService` e `ActivityMapper`, testes de validação dos DTOs e testes de integração para persistência e consumo/publicação Kafka.
