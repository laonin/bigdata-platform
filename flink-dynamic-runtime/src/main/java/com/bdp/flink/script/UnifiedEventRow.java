package com.bdp.flink.script;

import com.bdp.common.domain.ChangeKind;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.spi.script.EventRow;

import java.util.Collections;
import java.util.Map;

/**
 * Read-only EventRow adapter wrapping UnifiedEvent for Groovy feature script stages.
 */
public class UnifiedEventRow implements EventRow {
    private final UnifiedEvent event;

    public UnifiedEventRow(UnifiedEvent event) {
        this.event = event;
    }

    @Override
    public String getTableName() {
        return event == null ? null : event.getTableName();
    }

    @Override
    public long getEventTimeMs() {
        return event == null ? 0L : event.getEventTimeMs();
    }

    @Override
    public ChangeKind getChangeKind() {
        return event == null ? ChangeKind.INSERT : event.getChangeKind();
    }

    @Override
    public Map<String, Object> getFields() {
        if (event == null || event.getFields() == null) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(event.getFields());
    }
}
