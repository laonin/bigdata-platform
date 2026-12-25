package com.bdp.flink.operator;

import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.flink.control.ControlBroadcastEvent;
import org.apache.flink.api.common.state.MapStateDescriptor;
import org.apache.flink.api.common.typeinfo.BasicTypeInfo;
import org.apache.flink.api.common.typeinfo.TypeInformation;

/**
 * Shared Flink broadcast state descriptors for hot-reloading HBase lookup datasources & features.
 */
public final class BroadcastStateDescriptors {

    private BroadcastStateDescriptors() {
    }

    public static final MapStateDescriptor<Long, FeatureMetadataDto> FEATURE_META_STATE =
            new MapStateDescriptor<>(
                    "bdp-active-features",
                    BasicTypeInfo.LONG_TYPE_INFO,
                    TypeInformation.of(FeatureMetadataDto.class)
            );

    public static final MapStateDescriptor<Long, ControlBroadcastEvent.DatasourcePayload> DATASOURCE_META_STATE =
            new MapStateDescriptor<>(
                    "bdp-active-datasources",
                    BasicTypeInfo.LONG_TYPE_INFO,
                    TypeInformation.of(ControlBroadcastEvent.DatasourcePayload.class)
            );
}
