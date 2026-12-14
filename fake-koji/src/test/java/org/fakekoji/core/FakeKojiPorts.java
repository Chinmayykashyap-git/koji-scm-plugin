package org.fakekoji.core;

import org.fakekoji.xmlrpc.server.JavaServerConstants;

import java.io.IOException;
import java.net.ServerSocket;

/**
 * Set of ports for one fake-koji {@link org.fakekoji.server.JavaServer} instance in tests.
 * <p>
 * Use {@link #allocateFree()} so that tests running in parallel (e.g. surefire forkCount &gt; 1)
 * do not fight over the fixed default ports.
 */
public final class FakeKojiPorts {

    public static final FakeKojiPorts DEFAULT = new FakeKojiPorts(
            JavaServerConstants.DFAULT_RP2C_PORT,
            JavaServerConstants.DFAULT_DWNLD_PORT,
            JavaServerConstants.DFAULT_SCP_PORT,
            JavaServerConstants.DFAULT_WEBAP_PORT
    );

    public final int xmlRpc;
    public final int download;
    public final int scp;
    public final int webapp;

    public FakeKojiPorts(int xmlRpc, int download, int scp, int webapp) {
        this.xmlRpc = xmlRpc;
        this.download = download;
        this.scp = scp;
        this.webapp = webapp;
    }

    /**
     * Asks the OS for four distinct free ports. All sockets are held open at the same time, so the
     * ports are distinct from each other. They are released before returning, so there is a small
     * window in which someone else may take them; {@link FakeKojiTestUtil#startOrSkipIfPortBusy}
     * covers that case.
     */
    public static FakeKojiPorts allocateFree() {
        try (ServerSocket s1 = new ServerSocket(0);
             ServerSocket s2 = new ServerSocket(0);
             ServerSocket s3 = new ServerSocket(0);
             ServerSocket s4 = new ServerSocket(0)) {
            return new FakeKojiPorts(s1.getLocalPort(), s2.getLocalPort(), s3.getLocalPort(), s4.getLocalPort());
        } catch (IOException e) {
            throw new RuntimeException("Unable to allocate free ports for fake-koji", e);
        }
    }

    public String xmlRpcUrl(String host) {
        return "http://" + host + ":" + xmlRpc + "/RPC2";
    }

    public String downloadUrl(String host) {
        return "http://" + host + ":" + download;
    }

    @Override
    public String toString() {
        return "xmlRpc=" + xmlRpc + ", download=" + download + ", scp=" + scp + ", webapp=" + webapp;
    }
}
