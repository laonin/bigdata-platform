"""Extract unchanged static methods, leaving the source and working tree alone."""
import sys
from pathlib import Path

src, dest = map(Path,sys.argv[1:])


def subset(name, methods, imports):
    original = (src/(name+".java")).read_text()
    parts = [original.splitlines()[0], imports, "public final class "+name.split("/")[-1]+" {"]
    for signature in methods:
        start = original.index("    "+signature+"(")
        end = original.index("\n    }",start)+6
        parts.append(original[start:end])
    (dest/(name+".java")).write_text("\n".join(parts)+"\n}\n")


subset("BdpDynamicFeatureJob", ["public static void validateBootstrapSpec",
    "public static OffsetsInitializer resolveBootstrapStartingOffsets",
    "public static OffsetsInitializer resolveKafkaStartingOffsets"], """
import com.bdp.common.dto.flink.FlinkBootstrapSpecDto;
import com.bdp.flink.control.CutoverPlan;
import com.bdp.flink.source.BdpKafkaRecordDeserializationSchema;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import java.util.Locale;
""")
subset("control/CutoverPlan", ["public static void validate","private static IllegalArgumentException invalid"], """
import com.bdp.common.dto.flink.FlinkBootstrapSpecDto;
import java.util.*;
""")
