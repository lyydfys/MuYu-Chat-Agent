package com.muyuchat.mca.priv;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.system.Os;
import java.io.*;

/**
 * 探测 2：unix socket 上能否传文件描述符（M2 把 Surface 交给服务端的前提）。
 *
 * 客户端打开一个临时文件，把 fd 发给服务端；服务端往这个 fd 写一行；客户端读文件验证。
 */
public final class FdPassingProbe {

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("client")) {
            String path = "/data/local/tmp/mca-fd-probe.txt";
            new File(path).delete();
            FileOutputStream out = new FileOutputStream(path);
            Thread.sleep(800);
            LocalSocket s = new LocalSocket();
            s.connect(new LocalSocketAddress("mca-fd-probe", LocalSocketAddress.Namespace.ABSTRACT));
            s.setFileDescriptorsForSend(new FileDescriptor[]{ out.getFD() });
            OutputStream os = s.getOutputStream();
            os.write("SEND\n".getBytes("UTF-8"));
            os.flush();
            s.close();
            // 等一会儿再看文件里有没有内容
            Thread.sleep(800);
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(path), "UTF-8"));
            System.out.println("CLIENT file-content=[" + r.readLine() + "]");
            out.close();
            return;
        }
        LocalServerSocket server = new LocalServerSocket("mca-fd-probe");
        System.out.println("SERVER ready uid=" + android.os.Process.myUid());
        System.out.flush();
        LocalSocket client = server.accept();
        BufferedReader r = new BufferedReader(new InputStreamReader(client.getInputStream(), "UTF-8"));
        String line = r.readLine();
        FileDescriptor[] fds = client.getAncillaryFileDescriptors();
        System.out.println("SERVER got=" + line + " fds=" + (fds == null ? "null" : String.valueOf(fds.length)));
        if (fds != null && fds.length > 0) {
            FileOutputStream fout = new FileOutputStream(fds[0]);
            fout.write("FD-RECEIVED-OK".getBytes("UTF-8"));
            fout.flush();
            fout.close();
            System.out.println("SERVER wrote through received fd, os.fstat ok=" + (Os.fstat(fds[0]) != null));
        }
        System.out.flush();
        client.close(); server.close();
    }
}