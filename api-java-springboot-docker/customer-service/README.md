# Customer service

Java 17 / Spring Boot 3.2.5. A tabela PostgreSQL `customers` deve existir previamente,
com a restricao UNIQUE no CPF e os defaults de `id` e `data_criacao`; o servico nao
cria ou altera tabelas. O MongoDB armazena auditoria na colecao `customer_audit`.

Configure `POSTGRES_JDBC_URL` (URL JDBC completa), `POSTGRES_USER`, `POSTGRES_PASSWORD`,
`SPRING_DATA_MONGODB_URI`, `AUTH0_DOMAIN` (somente dominio, sem protocolo ou barra)
e `AUTH0_AUDIENCE`. O JWT Bearer deve ter emissor `https://<AUTH0_DOMAIN>/`, audiencia
correta, assinatura valida e estar dentro da validade. `SERVER_PORT` e opcional (8080).
Em Docker, use nomes de hosts alcancaveis pelo container, nao `localhost` para bancos
externos. Para gerar a imagem, execute `mvn -f customer-service\pom.xml package`
na raiz e depois `docker build -t customer-service customer-service`.

Todas as rotas abaixo exigem Bearer JWT. `GET /actuator/health` e publico.

* `POST /customers`: cria com `nome`, `cpf`, `dataNascimento`, `telefone`, `sexo`;
  retorna 201 e o cliente. Status inicial sempre `ATIVO`.
* `PUT /customers/{id}`: substitui `nome`, `dataNascimento`, `telefone`, `sexo`,
  `status` e retorna 200. CPF nao pode ser informado nem alterado.
* `GET /customers`: lista todos; `?status=ATIVO` ou `?status=INATIVO` filtra.
* `POST /customers/consultas`: consulta exclusivamente por CPF no corpo
  `{"cpf":"12345678901"}`, retornando 200 para ativo, 409 `CADASTRO_INATIVO`
  para inativo ou 404 `CLIENTE_NAO_ENCONTRADO`. O corpo evita expor CPF na URL.

CPF e telefone sao strings com exatamente 11 digitos ASCII (telefone inclui DDD);
nome nao vazio tem ate 50 caracteres, sexo nao vazio ate 9; data usa `dd/MM/yyyy`
e status aceita apenas `ATIVO` ou `INATIVO`. Campos desconhecidos sao rejeitados.
CPF duplicado, inclusive de cliente inativo, retorna 409 `CPF_DUPLICADO`, inclusive
sob concorrencia, pela restricao unica do PostgreSQL. Requisicoes invalidas retornam
400 `DADOS_INVALIDOS`. `id` e `dataCriacao` sao gerados pelo banco e nao podem
ser fornecidos pelo cliente. Uma lista inclui dados dos clientes inativos.

## Auditoria e consistencia

Gravacoes sao confirmadas no PostgreSQL antes de inserir uma auditoria no MongoDB
com write concern `ACKNOWLEDGED` (confirmacao do servidor primario, nao maioria);
nao existe transacao distribuida ou outbox. Os eventos de criacao, atualizacao,
listagem e consulta encontrada contem apenas operacao, ID interno quando aplicavel
e instante, sem dados pessoais nem credenciais. Consultas nao encontradas e
requisicoes invalidas nao geram evento. Uma resposta 2xx exige auditoria confirmada.
Se a auditoria falhar ou sua confirmacao for incerta, retorna 503
`AUDITORIA_INDISPONIVEL`: em gravacoes, `gravacaoConfirmada=true` e `customerId`
indicam que o PostgreSQL ja confirmou. Nao repita cegamente: consulte/reconcilie
antes de tentar novamente. Em leituras, `gravacaoConfirmada=false`. Uma falha de
confirmacao pode significar que o evento Mongo foi salvo mesmo com resposta 503;
nao ha reconciliacao automatica nem garantia de entrega da auditoria. Falhas no
PostgreSQL retornam 503 `BANCO_INDISPONIVEL` e podem deixar o resultado do commit
incerto. A aplicacao nao registra CPFs, corpos ou dados pessoais nos seus logs;
infraestrutura externa, incluindo proxies e bancos, deve ser configurada igualmente.
