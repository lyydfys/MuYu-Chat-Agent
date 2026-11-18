import com.muyuchat.mca.priv.EmbeddedPrivilegeController;
import com.muyuchat.mca.priv.PrivChannelState;
import com.muyuchat.mca.priv.PrivExecOutcome;
import com.muyuchat.mca.priv.PrivProtocol;
import com.muyuchat.mca.priv.PrivServerStaging;
import com.muyuchat.mca.priv.PrivTransport;
import com.muyuchat.mca.priv.SocketPrivTransport;
import java.io.File;
import java.util.Arrays;
import java.util.List;
import kotlin.jvm.functions.Function0;

/**
 * 真机自检（Java 壳）：直接驱动**已编译的生产 Kotlin 代码**
 * （PrivProtocol / PrivServerStaging / EmbeddedPrivChannel / EmbeddedPrivilegeController），
 * 对着真机上的内置通道服务端跑一遍。
 *
 * 不需要安装 APK：以 shell 身份用 app_process 跑即可。这样在没有安装权限的情况下，
 * 也能验证「App 侧真正会执行的那份代码」在真机上的行为。
 */
public final class PrivSelfTest {

    private static final File BASE = new File("/sdcard/Android/data/com.muyuchat.mca/files");
    private static final File JAR_SOURCE = new File("/data/local/tmp/mca-priv.jar");

    public static void main(String[] args) {
        final EmbeddedPrivilegeController controller = new EmbeddedPrivilegeController(
            BASE,
            new Function0<byte[]>() {
                @Override public byte[] invoke() {
                    try { return java.nio.file.Files.readAllBytes(JAR_SOURCE.toPath()); }
                    catch (Throwable t) { return null; }
                }
            },
            new Function0<PrivTransport>() {
                @Override public PrivTransport invoke() {
                    PrivServerStaging.Layout layout = PrivServerStaging.INSTANCE.layout(BASE);
                    String token = read(layout.getToken());
                    String proof = read(layout.getProof());
                    SocketPrivTransport transport = new SocketPrivTransport(PrivProtocol.PORT, 1500);
                    if (token != null && proof != null) transport.connect(token, proof);
                    return transport;
                }
            },
            new Function0<PrivTransport>() {
                @Override public PrivTransport invoke() { return null; }
            }
        );

        System.out.println("SELFTEST staged=" + (controller.ensureStaged() != null));
        System.out.println("SELFTEST state=" + controller.refresh());
        List<String> idArgv = Arrays.asList("id");
        System.out.println("SELFTEST exec-id=" + controller.exec(idArgv));
        System.out.println("SELFTEST exec-denied=" + controller.exec(Arrays.asList("ls", "-l", "/")));
        System.out.println("SELFTEST exec-getprop=" + controller.exec(Arrays.asList("getprop", "ro.build.type")));
        System.out.println("SELFTEST ping=" + controller.command("PING"));

        PrivProtocol.Reply create = controller.command("VCREATE 720 1280 320");
        System.out.println("SELFTEST create=" + create);
        if (create instanceof PrivProtocol.Reply.Ok) {
            String payload = ((PrivProtocol.Reply.Ok) create).getPayload().trim();
            int displayId = Integer.parseInt(payload);
            System.out.println("SELFTEST start=" + controller.command("VSTART " + displayId + " com.android.settings"));
            try { Thread.sleep(4000); } catch (InterruptedException ignored) { }
            PrivProtocol.Reply frame = controller.command("VFRAME " + displayId + " 80");
            int bytes = -1;
            boolean jpeg = false;
            if (frame instanceof PrivProtocol.Reply.Ok) {
                byte[] decoded = java.util.Base64.getDecoder().decode(((PrivProtocol.Reply.Ok) frame).getPayload().trim());
                bytes = decoded.length;
                jpeg = bytes > 2 && decoded[0] == (byte) 0xFF && decoded[1] == (byte) 0xD8;
            }
            System.out.println("SELFTEST frameBytes=" + bytes + " jpeg=" + jpeg);
            System.out.println("SELFTEST destroy=" + controller.command("VDESTROY " + displayId));
        }
        System.out.println("SELFTEST-DONE");
    }

    private static String read(File file) {
        try { return new String(java.nio.file.Files.readAllBytes(file.toPath()), "UTF-8").trim(); }
        catch (Throwable t) { return null; }
    }
}