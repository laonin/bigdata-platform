import com.bdp.explorer.hbase.HBaseCellCodec;
import java.nio.charset.StandardCharsets;

// Pure codec only. No HBase connection, configuration, table or client.
public final class HBaseCodecR104 {
    public static void main(String[] args) {
        byte[] octets = new byte[256];
        for (int i = 0; i < octets.length; i++) octets[i] = (byte) i;
        emit(octets);
        emit(new byte[]{'a', 0, (byte) 255});
        emit("a\\x00\\xFF".getBytes(StandardCharsets.UTF_8));
        emit(new byte[0]);
        emit(new byte[65537]); // cell truncation test, not a legal row key
    }

    private static void emit(byte[] input) {
        var result = HBaseCellCodec.decode(input);
        System.out.println(result.binary() + "\t" + result.truncated() + "\t"
                + result.originalBytes() + "\t" + result.text());
    }
}
