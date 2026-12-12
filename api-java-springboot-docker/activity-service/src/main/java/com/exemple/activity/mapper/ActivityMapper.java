package com.exemple.activity.mapper;

import com.exemple.activity.dto.*;
import com.exemple.activity.model.Activity;
import com.exemple.activity.model.ActivityLog;
import io.hypersistence.tsid.TSID;
import org.mapstruct.*;

import java.time.Instant;
import java.util.List;

/**
 * Define conversões entre eventos, documentos e DTOs de resposta.
 * O MapStruct gera a implementação como bean Spring e disponibiliza os tipos
 * indicados em {@code imports} para as expressões Java dos mapeamentos.
 */
@Mapper(componentModel = "spring", imports = {Instant.class, ActivityEvent.class, TSID.class})
public interface ActivityMapper {

    /**
     * Converte evento e payload em uma atividade, gerando ID e datas.
     * O título em texto é ignorado e o título criptografado vem do payload.
     * @param event envelope com usuário e tipo da operação
     * @param dto dados de escrita
     * @return documento de atividade mapeado
     */
    // Gera um novo TSID para a chave primária da atividade.
    @Mapping(target = "id", expression = "java(String.valueOf(TSID.fast().toLong()))")
    // O título é persistido exclusivamente no campo criptografado.
    @Mapping(target = "title", ignore = true)
    @Mapping(target = "encryptedTitle", source = "dto.encryptedTitle")
    // Mapeia o campo 'completed' do Record dto para o campo 'completed' da entidade Activity.
    @Mapping(target = "completed", source = "dto.completed")
    // Mapeia o 'userId' contido no envelope do evento Kafka para o campo 'userId' da entidade Activity.
    @Mapping(target = "userId", source = "event.userId")
    // Converte o Enum do tipo de evento (eventType) para String; se o tipo for nulo, atribui valor nulo.
    @Mapping(target = "eventType", expression = "java(event.getEventType() != null ? event.getEventType().name() : null)")
    // Gera o timestamp da data/hora atual no momento da conversão para marcar a criação do registro.
    @Mapping(target = "timestamp", expression = "java(Instant.now())")
    // Gera o timestamp da data/hora atual no momento da conversão para a última atualização do registro.
    @Mapping(target = "timestampUpdate", expression = "java(Instant.now())")
    @Mapping(target = "cacheRevision", ignore = true)
    @Mapping(target = "appliedOperationIds", ignore = true)
    Activity activityEntity(ActivityEvent event, ActivityWritePayload dto);

    /**
     * Combina informações do evento e do log de origem em um documento de log.
     * @param event envelope com usuário e tipo da operação
     * @param dto log de origem, com ID e timestamp opcionais
     * @return documento de log mapeado
     */
    // Define o ID do log: utiliza o ID existente do dto ou gera um novo TSID de 64 bits caso seja nulo.
    @Mapping(target = "id", expression = "java(dto.getId() != null ? dto.getId() : String.valueOf(TSID.fast().toLong()))")
    // Extrai o 'userId' do evento Kafka e o insere no registro de log.
    @Mapping(target = "userId", source = "event.userId")
    // Converte o Enum do tipo de evento em String de forma segura para gravar no log.
    @Mapping(target = "eventType", expression = "java(event.getEventType() != null ? event.getEventType().name() : null)")
    // Garante a presença do timestamp original do dto ou atribui a data e hora atuais como fallback.
    @Mapping(target = "timestamp", expression = "java(dto.getTimestamp() != null ? dto.getTimestamp() : Instant.now())")
    // Mapeia a rota consultada a partir do dto de log.
    @Mapping(target = "route", source = "dto.route")
    // Mapeia a quantidade total de registros consultados.
    @Mapping(target = "totalRecordsConsulted", source = "dto.totalRecordsConsulted")
    // Mapeia o código de status HTTP (ex: 200, 404, 500) vindo do dto de log.
    @Mapping(target = "statusCode", source = "dto.statusCode")
    // Mapeia o status da operação ("SUCCESS" ou "ERROR").
    @Mapping(target = "status", source = "dto.status")
    // Mapeia a mensagem genérica de erro.
    @Mapping(target = "errorMessage", source = "dto.errorMessage")
    ActivityLog toActivityLog(ActivityEvent event, ActivityLog dto);

    /**
     * Atualiza a entidade existente com valores não nulos do payload, preservando
     * ID, proprietário e data de criação; atualiza também a data de alteração.
     * @param event envelope com o tipo da operação
     * @param dto dados de escrita
     * @param entity entidade alterada pelo MapStruct no próprio objeto
     */
    // Configura o MapStruct para ignorar propriedades nulas recebidas no DTO, permitindo atualizações parciais.
    @BeanMapping(nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.IGNORE)
    // Ignora a alteração do ID para manter o identificador original já existente no MongoDB.
    @Mapping(target = "id", ignore = true)
    // Ignora a alteração da data de criação original para preservar o histórico de quando a entidade foi criada.
    @Mapping(target = "timestamp", ignore = true)
    // Preserva o proprietário original durante atualizações.
    @Mapping(target = "userId", ignore = true)
    @Mapping(target = "title", ignore = true)
    @Mapping(target = "encryptedTitle", source = "dto.encryptedTitle")
    // Atualiza o 'eventType' com o valor do evento em String; se for nulo, mantém o 'eventType' original da entidade.
    @Mapping(target = "eventType", expression = "java(event.getEventType() != null ? event.getEventType().name() : entity.getEventType())")
    // Sobrescreve o campo 'timestampUpdate' com a data e hora exatas de quando a atualização parcial foi executada.
    @Mapping(target = "timestampUpdate", expression = "java(Instant.now())")
    @Mapping(target = "cacheRevision", ignore = true)
    @Mapping(target = "appliedOperationIds", ignore = true)
    void updateEntityFromDto(ActivityEvent event, ActivityWritePayload dto, @MappingTarget Activity entity);

    /**
     * Converte uma atividade para o formato de resposta externo.
     * @param activity atividade de origem
     * @return resposta externa mapeada
     */
    @Mapping(target = "id", source = "id")
    @Mapping(target = "title", source = "title")
    @Mapping(target = "completed", source = "completed")
    ActivityResponseExternal toActivityResponse(Activity activity);
    /**
     * Converte uma lista usando o mapeamento individual para resposta externa.
     * @param activities atividades de origem
     * @return lista de respostas externas
     */
    List<ActivityResponseExternal> toActivityResponseList(List<Activity> activities);

    /**
     * Converte uma atividade para a resposta interna, incluindo as datas.
     * @param activity atividade de origem
     * @return resposta interna mapeada
     */
    @Mapping(target = "id", source = "id")
    @Mapping(target = "title", source = "title")
    @Mapping(target = "completed", source = "completed")
    @Mapping(target = "createDate", source = "timestamp")
    @Mapping(target = "updateDate", source = "timestampUpdate")
    ActivityResponseInternal toActivityResponseInternal(Activity activity);

    /**
     * Converte uma lista usando o mapeamento individual para resposta interna.
     * @param activities atividades de origem
     * @return lista de respostas internas
     */
    List<ActivityResponseInternal> toActivityResponseInternalList(List<Activity> activities);
}
