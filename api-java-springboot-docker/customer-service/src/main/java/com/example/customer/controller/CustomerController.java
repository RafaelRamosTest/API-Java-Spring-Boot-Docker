package com.example.customer.controller;

// --- CONTRATOS, DOMÍNIO E EXCEÇÕES ---

// DTOs de entrada da API: agrupa as classes/records CreateInput, UpdateInput e Lookup usadas nos @RequestBody.
import com.example.customer.dto.CustomerRequests;

// Exceção de negócio customizada: permite lançar erros padronizados com código e status HTTP (ex.: "DADOS_INVALIDOS", 400).
import com.example.customer.exception.CustomerException;

// Entidade/modelo de domínio: representa o cliente e é usada atualmente como retorno direto no endpoint /consultas.
import com.example.customer.model.Customer;

// Enum de status do cliente: define os valores permitidos (ex.: ATIVO, INATIVO) usados na conversão do filtro de listagem.
import com.example.customer.model.CustomerStatus;

// --- AUDITORIA ---

// Contexto de auditoria: fornece a constante OPERATION_ID usada como chave no HttpServletRequest
// para correlacionar a requisição HTTP ao operationId gerado.
import com.example.customer.audit.CustomerAuditContext;


// --- CAMADA DE SERVIÇO ---

// Serviço de operações assíncronas: recebe o submit de CREATE/UPDATE, devolve o SubmissionResponse
// e consulta o andamento via get(operationId, subject).
import com.example.customer.service.CustomerOperations;

// Serviço de leitura síncrona: executa consultas diretas no banco (listagem paginada e busca por CPF).
import com.example.customer.service.CustomerService;


// --- UTILITÁRIOS PADRÃO DO JAVA ---

// Define a configuração regional (idioma/país). Usado como Locale.ROOT em toUpperCase(Locale.ROOT)
// para evitar bugs de conversão de maiúsculas/minúsculas em diferentes idiomas de sistema operacional.
import java.util.Locale;


// --- WEB E VALIDAÇÃO (JAKARTA / SPRING) ---

// Representa a requisição HTTP recebida (headers, atributos, IP etc.).
// Usado aqui para anexar o atributo OPERATION_ID para leitura posterior por filtros/interceptors de auditoria.
import jakarta.servlet.http.HttpServletRequest;

// Ativa a validação recursiva dos campos internos de um objeto @RequestBody conforme anotações do DTO (@NotBlank, @Size, etc.).
import jakarta.validation.Valid;

// Valida que um parâmetro numérico (@PathVariable ou @RequestParam) seja estritamente maior que zero (ex.: id e pagina).
import jakarta.validation.constraints.Positive;

// Enum com os códigos de status HTTP padrão (ex.: HttpStatus.OK, CREATED, ACCEPTED) usados no @ResponseStatus.
import org.springframework.http.HttpStatus;

// Ativa o Bean Validation no nível da classe do controller para validar @PathVariable e @RequestParam diretamente nos métodos.
import org.springframework.validation.annotation.Validated;

// Mapeia requisições HTTP GET (leitura/consulta) para métodos do controller.
import org.springframework.web.bind.annotation.GetMapping;

// Extrai valores dinâmicos da própria URL (ex.: o {id} em /customers/{id} ou {operationId}).
import org.springframework.web.bind.annotation.PathVariable;

// Mapeia requisições HTTP POST (criação ou consultas com payload no corpo) para métodos do controller.
import org.springframework.web.bind.annotation.PostMapping;

// Mapeia requisições HTTP PUT (atualização completa ou substituição de recurso) para métodos do controller.
import org.springframework.web.bind.annotation.PutMapping;

// Desserializa automaticamente o corpo JSON da requisição HTTP para o DTO Java informado no parâmetro.
import org.springframework.web.bind.annotation.RequestBody;

// Define o prefixo de rota base para todos os endpoints do controller ("/customers").
import org.springframework.web.bind.annotation.RequestMapping;

// Extrai parâmetros da query string da URL (ex.: ?status=ATIVO&pagina=1), com suporte a optional e valor padrão.
import org.springframework.web.bind.annotation.RequestParam;

// Define qual código HTTP será devolvido por padrão quando o método concluir sem lançar exceção.
import org.springframework.web.bind.annotation.ResponseStatus;

// Marca a classe como um controller REST (combina @Controller + @ResponseBody), serializando o retorno diretamente em JSON.
import org.springframework.web.bind.annotation.RestController;


// --- SEGURANÇA (SPRING SECURITY / OAUTH2 JWT) ---

// Injeta no parâmetro do método o principal (usuário autenticado) presente no SecurityContext da requisição atual.
import org.springframework.security.core.annotation.AuthenticationPrincipal;

// Representa o token JWT decodificado e validado pelo Spring Security; permite ler claims como getSubject() (identificador do usuário).
import org.springframework.security.oauth2.jwt.Jwt;

/** Expõe as operações HTTP de clientes e encaminha escritas para processamento assíncrono. */
@RestController // Marca a classe como controller REST do Spring MVC e serializa automaticamente os retornos em JSON.
@RequestMapping("/customers") // Define o prefixo base /customers para todos os endpoints deste controller.
@Validated // Habilita validação de parâmetros de método (@Positive, @NotNull em @PathVariable/@RequestParam) via AOP.
class CustomerController { // Classe package-private: restringe acesso direto fora do pacote, mantendo o Spring MVC funcional via reflexão.
    private final CustomerService service; // Dependência imutável para consultas síncronas (listagem paginada e busca por CPF).
    private final CustomerOperations operations; // Dependência imutável para envio e acompanhamento de operações assíncronas.

    /** Recebe os serviços de consulta e de acompanhamento das operações assíncronas. */
    CustomerController(CustomerService service, CustomerOperations operations) { // Construtor único usado pelo Spring para injeção de dependência sem exigir @Autowired.
        this.service = service; // Armazena a instância de leitura síncrona na referência final da classe.
        this.operations = operations; // Armazena a instância de operações assíncronas na referência final da classe.
    } // Encerra o construtor do controller.

    /** Valida e registra uma criação; o ID da operação permite acompanhar sua conclusão. */
    @PostMapping // Mapeia POST /customers para submissão assíncrona de criação de cliente.
    @ResponseStatus(HttpStatus.OK) // Retorna 200 OK; para envio assíncrono com operationId, 202 Accepted costuma ser mais semântico.
    CustomerOperations.SubmissionResponse create( // Método package-private que devolve o comprovante de submissão (SubmissionResponse).
                                                  @Valid @RequestBody CustomerRequests.CreateInput request, // Desserializa o JSON para CreateInput e dispara Bean Validation (@Valid -> 400 se inválido).
                                                  @AuthenticationPrincipal Jwt jwt, // Injeta o JWT autenticado; risco de NullPointerException em jwt.getSubject() se vier null ou sem sub.
                                                  HttpServletRequest http) { // Objeto da requisição usado para anexar metadados lidos por filtro/interceptor de auditoria.
        var result = operations.submit("CREATE", null, request.toOperation(), jwt.getSubject()); // Mapeia o DTO e submete o comando CREATE sem ID (null) vinculado ao subject do JWT.
        http.setAttribute(CustomerAuditContext.OPERATION_ID, result.operationId()); // Salva operationId no request para correlação/auditoria no ciclo do filtro.
        return result; // Serializa e devolve o SubmissionResponse em JSON.
    }

    /** Registra uma alteração associada ao usuário autenticado para processamento posterior. */
    @PutMapping("/{id}") // Mapeia PUT /customers/{id} para submeter uma atualização assíncrona do cliente identificado pelo path variable id.
    @ResponseStatus(HttpStatus.OK) // Define 200 OK como resposta padrão; como o retorno é um SubmissionResponse de operação assíncrona, 202 Accepted também costuma ser avaliado por semântica.
    CustomerOperations.SubmissionResponse update( // Método package-private invocado pelo Spring MVC via reflexão, retornando o comprovante/protocolo da operação (SubmissionResponse).
                                                  @PathVariable @Positive long id, // Extrai {id} da URL como primitivo long; @Positive exige valor maior que zero (400 via @Validated se <= 0).
                                                  @Valid @RequestBody CustomerRequests.UpdateInput request, // Desserializa o JSON para UpdateInput e executa Bean Validation (@Valid) antes da execução (400 se inválido).
                                                  @AuthenticationPrincipal Jwt jwt, // Injeta o JWT autenticado pelo Spring Security; risco de NullPointerException em jwt.getSubject() se jwt vier null ou sem claim sub.
                                                  HttpServletRequest http) { // Requisição HTTP atual usada para pendurar atributos de correlação consumidos por filtro, interceptor ou aspect de auditoria.
        var result = operations.submit("UPDATE", id, request.toOperation(), jwt.getSubject()); // Converte UpdateInput para o payload operacional e enfileira/submete o comando UPDATE para o id informado, amarrado ao subject do JWT.
        http.setAttribute(CustomerAuditContext.OPERATION_ID, result.operationId()); // Registra o operationId no escopo do request para auditoria/rastreamento no encerramento do ciclo HTTP.
        return result; // Serializa e devolve SubmissionResponse (ex.: operationId e estado inicial) em JSON.
    }

    /** Consulta apenas uma operação pertencente ao subject autenticado. */
    @GetMapping("/operations/{operationId}") // Mapeia GET /customers/operations/{operationId} para consultar o estado atual e o resultado de uma operação assíncrona (ex.: PENDING, COMPLETED, FAILED).
    CustomerOperations.OperationResponse operation( // Método package-private invocado pelo Spring MVC via reflexão, retornando os detalhes da operação (OperationResponse) em JSON.
                                                    @PathVariable java.util.UUID operationId, // Extrai {operationId} da URL e converte para UUID (importado via FQN no parâmetro; UUID inválido retorna 400).
                                                    @AuthenticationPrincipal Jwt jwt) { // Injeta o JWT autenticado pelo Spring Security; risco de NullPointerException em jwt.getSubject() se vier null ou sem claim sub.
        return operations.get(operationId, jwt.getSubject()); // Busca a operação no serviço filtrando/validando pelo subject do JWT (mitigação de IDOR e retorno direto do estado).
    }

    /** Lista clientes por página, normalizando o status para aceitar diferentes capitalizações. */
    @GetMapping // Mapeia GET /customers para consulta paginada de clientes, com filtro opcional de status.
    CustomerService.CustomerPage list( // Método package-private usado pelo Spring MVC via reflexão, retornando a página de clientes (CustomerPage) em JSON.
                                       @RequestParam(required = false) String status, // Parâmetro opcional ?status=... na query string; aceita variações de caixa/espaços antes da normalização.
                                       @RequestParam(defaultValue = "1") @Positive int pagina) { // Número da página (padrão 1); @Positive exige > 0 via @Validated na classe (400 se <= 0).
        if (status == null) { // Se nenhum filtro de status foi informado, evita parse de enum e segue para listagem geral.
            return service.list(null, pagina); // Delega a consulta paginada sem filtro de status para a camada de serviço síncrona.
        } // Encerra o caminho sem filtro de status.
        CustomerStatus parsed; // Variável local que receberá o enum CustomerStatus validado após normalização.
        try { // Protege a conversão de String para enum contra valores fora do domínio esperado.
            parsed = CustomerStatus.valueOf(status.trim().toUpperCase(Locale.ROOT)); // Remove espaços, normaliza em caixa alta com Locale.ROOT (evita bugs de idioma) e converte para enum.
        } catch (IllegalArgumentException ex) { // Captura falha de conversão quando o texto não corresponde a nenhum valor de CustomerStatus.
            throw new CustomerException("DADOS_INVALIDOS", 400); // Traduz o erro de entrada para exceção de domínio mapeada como 400 Bad Request.
        } // Encerra o tratamento de exceção do parse.
        return service.list(parsed, pagina); // Executa a busca paginada filtrando apenas por clientes no CustomerStatus informado.
    }

    /** Consulta um cliente pelo CPF validado sem colocá-lo na URL. */
    @PostMapping("/consultas") // Mapeia POST /customers/consultas para buscar um cliente por CPF enviando o dado no corpo JSON (evita expor CPF na URL/query string e em logs de acesso).
    Customer findByCpf( // Método package-private invocado pelo Spring MVC via reflexão; retorna a entidade Customer diretamente (avaliar DTO de resposta para não vazar campos internos).
                        @Valid @RequestBody CustomerRequests.Lookup request) { // Desserializa o JSON para Lookup e executa Bean Validation (@Valid) no CPF antes da consulta (400 se inválido/ausente).
        return service.findByCpf(request.cpf()); // Delega a consulta síncrona ao CustomerService usando o CPF sem máscara (alinhado ao VARCHAR(11) de customers).
    }
}
