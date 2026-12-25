package com.bdp.common.dto.flink;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.io.Serializable;

/**
 * Maps a single Kafka topic to its authoritative platform datasource metadata for Flink deserialization.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class TopicSourceBindingDto implements Serializable {
    private static final long serialVersionUID = 1L;

    private String topic;
    private long datasourceId;
    private String datasourceCode;
    private String eventFormat;
    private String discriminatorField;

    public TopicSourceBindingDto() {
    }

    public TopicSourceBindingDto(String topic,
                                 long datasourceId,
                                 String datasourceCode,
                                 String eventFormat,
                                 String discriminatorField) {
        this.topic = topic;
        this.datasourceId = datasourceId;
        this.datasourceCode = datasourceCode;
        this.eventFormat = eventFormat;
        this.discriminatorField = discriminatorField;
    }

    public String getTopic() {
        return topic;
    }

    public void setTopic(String topic) {
        this.topic = topic;
    }

    public long getDatasourceId() {
        return datasourceId;
    }

    public void setDatasourceId(long datasourceId) {
        this.datasourceId = datasourceId;
    }

    public String getDatasourceCode() {
        return datasourceCode;
    }

    public void setDatasourceCode(String datasourceCode) {
        this.datasourceCode = datasourceCode;
    }

    public String getEventFormat() {
        return eventFormat;
    }

    public void setEventFormat(String eventFormat) {
        this.eventFormat = eventFormat;
    }

    public String getDiscriminatorField() {
        return discriminatorField;
    }

    public void setDiscriminatorField(String discriminatorField) {
        this.discriminatorField = discriminatorField;
    }

    @Override
    public String toString() {
        return "TopicSourceBindingDto{" +
                "topic='" + topic + '\'' +
                ", datasourceId=" + datasourceId +
                ", datasourceCode='" + datasourceCode + '\'' +
                ", eventFormat='" + eventFormat + '\'' +
                ", discriminatorField='" + discriminatorField + '\'' +
                '}';
    }
}
