package com.muyuchat.mca.priv;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import java.io.*;

/** 探测：app_process 进程里能否用 abstract unix socket 通信（M2 的 fd 传递前提）。 */
public final class LocalSocketProbe {
    public static void main(String[] args) {
        try {
            if (args.length > 0 && args[0].equals("client")) {
                Thread.sleep(800);
                LocalSocket s = new LocalSocket();
                s.connect(new LocalSocketAddress("mca-priv-probe", LocalSocketAddress.Namespace.ABSTRACT));
                BufferedWriter w = new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), "UTF-8"));
                BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
                w.write("PING\n"); w.flush();
                System.out.println("CLIENT reply=" + r.readLine());
                s.close();
                return;
            }
            LocalServerSocket server = new LocalServerSocket("mca-priv-probe");
            System.out.println("SERVER ready uid=" + android.os.Process.myUid());
            System.out.flush();
            LocalSocket client = server.accept();
            BufferedReader r = new BufferedReader(new InputStreamReader(client.getInputStream(), "UTF-8"));
            BufferedWriter w = new BufferedWriter(new OutputStreamWriter(client.getOutputStream(), "UTF-8"));
            String line = r.readLine();
            System.out.println("SERVER got=" + line);
            w.write("PONG to " + line + "\n"); w.flush();
            System.out.flush();
            client.close(); server.close();
        } catch (Throwable t) {
            System.out.println("PROBE-ERROR " + t);
            t.printStackTrace(System.out);
        }
    }
}