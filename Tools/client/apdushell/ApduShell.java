package apdushell;
import java.io.*;
import java.net.InetSocketAddress;
import java.util.*;
import javax.smartcardio.*;
import com.oracle.javacard.ams.*;
import com.oracle.javacard.ams.config.*;
import com.oracle.javacard.ams.script.*;

/** Nap CAP vao simulator, install applet, chon applet, roi cho go APDU (hex) tu ban phim. */
public class ApduShell {
    static String isd = "aid:A000000151000000";

    static byte[] hex(String s) {
        s = s.replaceAll("[^0-9A-Fa-f]", "");
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02X ", x));
        return sb.toString().trim();
    }

    /** Goi build-applet.ps1 de bien dich + convert file .java; tra ve {capPath, pkgAidHex, appletAidHex}. */
    static String[] build(String javaFile, String script) throws Exception {
        ProcessBuilder pb = new ProcessBuilder("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                "-File", script, javaFile);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String cap = null, pkg = null, app = null;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String l;
            while ((l = br.readLine()) != null) {
                if (l.startsWith("@@CAP=")) cap = l.substring(6).trim();
                else if (l.startsWith("@@PKG=")) pkg = l.substring(6).trim();
                else if (l.startsWith("@@APPLET=")) app = l.substring(9).trim();
                else if (!l.isBlank()) System.out.println(l);
            }
        }
        if (p.waitFor() != 0 || cap == null) {
            System.out.println("Build that bai, xem thong bao o tren.");
            System.exit(1);
        }
        return new String[]{cap, pkg, app};
    }

    public static void main(String[] a) throws Exception {
        // Che do 1 (nap file .cap):  <cap> <props> <pkgAID> <appletAID> [host]
        // Che do 2 (tu build .java): <file.java> <props> <build-applet.ps1> [host]
        String capPath, pkgHex, appHex, hostArg;
        if (a[0].toLowerCase().endsWith(".java")) {
            String[] r = build(a[0], a[2]);
            capPath = r[0]; pkgHex = r[1]; appHex = r[2];
            hostArg = a.length > 3 ? a[3] : null;
        } else {
            if (a.length < 4 || !a[0].toLowerCase().endsWith(".cap")) {
                System.out.println("Khong chay duoc: dang chon \"" + a[0] + "\"");
                System.out.println("-> Hay mo (hoac chon trong Package Explorer) 1 file applet .java roi Run lai.");
                System.exit(1);
            }
            capPath = a[0]; pkgHex = a[2]; appHex = a[3];
            hostArg = a.length > 4 ? a[4] : null;
        }
        CAPFile cap = CAPFile.from(capPath);
        Properties props = new Properties();
        props.load(new FileInputStream(a[1]));
        String pkg = "aid:" + pkgHex, app = "aid:" + appHex;
        String[] host = (hostArg != null ? hostArg : "localhost:9025").split(":");

        AMService ams = AMServiceFactory.getInstance("GP2.2");
        ams.setProperties(props);
        AMSession deploy = ams.openSession(isd).load(pkg, cap.getBytes()).install(pkg, app, app).close();
        AMSession undeploy = ams.openSession(isd).uninstall(app).unload(pkg).close();

        TerminalFactory tf = TerminalFactory.getInstance("SocketCardTerminalFactoryType",
                List.of(new InetSocketAddress(host[0], Integer.parseInt(host[1]))), "SocketCardTerminalProvider");
        CardTerminal t = tf.terminals().list().get(0);
        if (!t.waitForCardPresent(10000)) { System.out.println("Khong ket noi duoc simulator"); System.exit(1); }
        Card c = t.connect("*");
        CardChannel ch = c.getBasicChannel();

        // Don dep ban cai cu (neu lan chay truoc khong thoat bang 'exit'); loi "chua co" thi bo qua
        try { new APDUScript().append(undeploy).run(ch); } catch (Exception ignored) { }
        new APDUScript().append(deploy).run(ch);
        System.out.println("Da nap + install applet " + appHex);
        ResponseAPDU r = ch.transmit(new CommandAPDU(0x00, 0xA4, 0x04, 0x00, hex(appHex), 256));
        System.out.println("SELECT -> " + hex(r.getBytes()));

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        System.out.println("Nhap APDU dang hex (vd: A0 00 00 00), 'exit' de thoat:");
        String line;
        while (true) {
            System.out.print("> ");
            line = in.readLine();
            if (line == null || line.trim().equalsIgnoreCase("exit")) break;
            if (line.trim().isEmpty()) continue;
            try {
                r = ch.transmit(new CommandAPDU(hex(line)));
                byte[] d = r.getData();
                System.out.println("  data: " + hex(d) + (d.length > 0 ? "   (\"" + new String(d, "ISO-8859-1") + "\")" : ""));
                System.out.printf("  SW  : %04X%n", r.getSW());
            } catch (Exception e) { System.out.println("  Loi: " + e); }
        }
        new APDUScript().append(undeploy).run(ch);
        c.disconnect(true);
        System.exit(0);
    }
}
