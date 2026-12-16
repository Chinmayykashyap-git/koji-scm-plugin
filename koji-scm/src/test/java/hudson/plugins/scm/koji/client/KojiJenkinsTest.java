/*
 * The MIT License
 *
 * Copyright 2018 zzambers.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package hudson.plugins.scm.koji.client;

import hudson.FilePath;
import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Result;
import hudson.model.TaskListener;
import hudson.plugins.scm.koji.Constants;
import hudson.plugins.scm.koji.KojiBuildProvider;
import hudson.plugins.scm.koji.KojiEnvVarsAction;
import hudson.plugins.scm.koji.KojiRevisionState;
import hudson.plugins.scm.koji.KojiSCM;
import hudson.plugins.scm.koji.RealKojiXmlRpcApi;
import hudson.scm.PollingResult;
import hudson.tasks.Shell;

import org.fakekoji.core.FakeKojiPorts;
import org.fakekoji.core.FakeKojiTestUtil;
import org.fakekoji.server.JavaServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static hudson.plugins.scm.koji.client.KojiListBuildsTest.createLocalhostKojiBuildProvider;

@WithJenkins
public class KojiJenkinsTest {
    @TempDir
    static Path temporaryFolder;
    public static JavaServer javaServer = null;
    private static FakeKojiPorts ports;

    @BeforeAll
    public static void beforeClass() throws Exception {
        /* create fake koji server (with data) */
        temporaryFolder.toFile().mkdirs();
        /* start fake-koji server, skip if its ports are taken (e.g. by a parallel test fork) */
        ports = FakeKojiPorts.allocateFree();
        // xml-rpc responses are cached per url in a static (per JVM) cache; a previous fake-koji on the
        // same url had different build ids (they are derived from the data dir path), so drop them
        BuildMatcher.clearCachedResponses(ports.xmlRpcUrl("localhost"));
        javaServer = FakeKojiTestUtil.startOrSkipIfPortBusy(
                FakeKojiTestUtil.createDefaultFakeKojiServerWithData(temporaryFolder.toFile(), ports));
    }

    @AfterAll
    public static void afterClass() {
        /* stop fake-koji */
        if (javaServer != null) {
            javaServer.stop();
        }
    }

    private List<KojiBuildProvider> createKojiBuildProviders() {
        return Collections.singletonList(createLocalhostKojiBuildProvider(ports));
    }

    public void runTest(JenkinsRule j, RealKojiXmlRpcApi kojiXmlRpcApi, String shellScript, boolean successExpected, String id) throws Exception {
        /* create new jenkins free style project */
        FreeStyleProject project = j.createFreeStyleProject();


        /* create KojiSCM plugin instance */
        KojiSCM scm = new KojiSCM(
                createKojiBuildProviders(),
                kojiXmlRpcApi,
                "rpms",
                true,
                false,
                10
        );
        /* set new KojiSCM plugin instance as scm for project */
        project.setScm(scm);
        /* set shell string executed by the project */
        project.getBuildersList().add(new Shell(shellScript));
        /* schedule build and get it (wait for it to finish) */
        FreeStyleBuild build = project.scheduleBuild2(0).get();
        /* Print log (of the build) to stdout */
        try (FileInputStream fis = new FileInputStream(build.getLogFile())) {
            for (;;) {
                int readByte = fis.read();
                if (readByte < 0) {
                    break;
                }
                System.out.write(readByte);
            }
        }
        System.out.flush();
        /* get result of the build and check it meets expectations */
        Result result = build.getResult();
        for(int x = 0; x < 3; x++){
            Thread.sleep(50);//time for stream to flush
            System.out.println("Evaluating " + id + " in " + x + ". Is " + result + ", should be " + successExpected);
        }
        Assertions.assertEquals(successExpected, result == Result.SUCCESS);
    }

    @Test
    public void testExistingBuild(JenkinsRule j) throws Exception {
        /* Test koji scm plugin on existing fake-koji build(s) 
           -> should end with success */
        String shellString = "find rpms | grep \"java-1.8.0-openjdk.*x86_64.tarxz\"\n"
                + "find rpms | grep \"java-1.8.0-openjdk.*src.tarxz\"";
        runTest(j,
                new RealKojiXmlRpcApi(
                        "java-1.8.0-openjdk",
                        "x86_64 src",
                        "fastdebug-f24.*",
                        "",
                        null
                ),
                shellString,
                false,
                "testExistingBuild"
        );
    }

    @Test
    public void testNonExistingBuild(JenkinsRule j) throws Exception {
        /* Test koji scm plugin on non-existing fake-koji build(s)
           -> should not end with success */
        String shellString = "! find rpms | grep \".*tarxz\"";
        runTest(j,
                new RealKojiXmlRpcApi(
                        "non-existing-build",
                        "x86_64,src",
                        "fastdebug-f24.*",
                        "",
                        null
                ),
                shellString,
                false,
                "testNonExistingBuild"
        );
    }

    @Test
    public void testNoAllowlistWorks(JenkinsRule j) throws Exception {
        String shellString = "find rpms ;  a=`find rpms | wc -l ` ; test $a -eq 2 ";
        runTest(j,
                new RealKojiXmlRpcApi(
                        "java-1.8.0-openjdk",
                        "x86_64",
                        ".*",
                        null,
                        ""
                ),
                shellString,
                true,
                "testNoAllowlistWorks"
        );
    }

    @Test
    public void testAllowlistWorks(JenkinsRule j) throws Exception {
        String shellString = "find rpms ; a=`find rpms | wc -l ` ; test $a -eq 1 ";
        runTest(j,
                new RealKojiXmlRpcApi(
                        "java-1.8.0-openjdk",
                        "x86_64",
                        ".*",
                        null,
                        ".*nothing.*"
                ),
                shellString,
                true,
                "testAllowlistWorks"
        );
    }

    @Test
    public void testDenyListExcludesNothing(JenkinsRule j) throws Exception {
        String shellString = "find rpms ; a=`find rpms | wc -l ` ; test $a -eq 2 ";
        runTest(j,
                new RealKojiXmlRpcApi(
                        "java-1.8.0-openjdk",
                        "x86_64",
                        ".*",
                        ".*nothing.*",
                        ".*"
                ),
                shellString,
                true,
                "testDenylistExcludesNothing"
        );
    }

    @Test
    public void testDenyListExcludes(JenkinsRule j) throws Exception {
        String shellString = "find rpms; a=`find rpms | wc -l ` ; test $a -eq 1 ";
        runTest(j,
                new RealKojiXmlRpcApi(
                        "java-1.8.0-openjdk",
                        "x86_64",
                        ".*",
                        ".*java.*",
                        ".*"
                ),
                shellString,
                true,
                "testDenyListExcludes"
        );
    }

    //TODO add test which will test that denylist and allowlist are acting in proper order
    //the order is crucial, the  oposite direction do not have meaning
    //it seesm that we do nothave enough data for this in generator

    private static final class RecordingTestBuilder extends TestBuilder {
        private final AtomicBoolean executed;

        RecordingTestBuilder(AtomicBoolean executed) {
            this.executed = executed;
        }

        @Override
        public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener) throws InterruptedException, IOException {
            executed.set(true);
            return true;
        }
    }

    private KojiSCM createMatchingSingleBuildScm(boolean allowEmptyCheckout) {
        KojiSCM scm = new KojiSCM(
                createKojiBuildProviders(),
                new RealKojiXmlRpcApi(
                        "java-1.8.0-openjdk",
                        "x86_64",
                        ".*",
                        null,
                        ""
                ),
                "rpms",
                true,
                false,
                1
        );
        scm.setAllowEmptyCheckout(allowEmptyCheckout);
        return scm;
    }

    private KojiSCM createNonExistentPackageScm(boolean allowEmptyCheckout) {
        KojiSCM scm = new KojiSCM(
                createKojiBuildProviders(),
                new RealKojiXmlRpcApi(
                        "non-existing-build",
                        "x86_64,src",
                        "fastdebug-f24.*",
                        "",
                        null
                ),
                "rpms",
                true,
                false,
                10
        );
        scm.setAllowEmptyCheckout(allowEmptyCheckout);
        return scm;
    }

    @Test
    public void testEmptyCheckoutAllowedWhenAllBuildsProcessedSucceeds(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        KojiSCM scm = createMatchingSingleBuildScm(true);
        Assertions.assertTrue(scm.isAllowEmptyCheckout());
        project.setScm(scm);

        AtomicBoolean builderExecuted = new AtomicBoolean(false);
        project.getBuildersList().add(new RecordingTestBuilder(builderExecuted));

        FreeStyleBuild firstBuild = project.scheduleBuild2(0).get();
        Assertions.assertEquals(Result.SUCCESS, firstBuild.getResult());
        Assertions.assertTrue(builderExecuted.get(), "First build should execute build step");
        Assertions.assertNotNull(firstBuild.getAction(KojiEnvVarsAction.class), "First build should attach KojiEnvVarsAction");

        // Remove build.xml so the second build queries Koji rather than re-using the stored build
        File buildXml = new File(project.getRootDir(), Constants.BUILD_XML);
        Assertions.assertTrue(buildXml.delete(), "build.xml should exist after first build and be deleted");
        builderExecuted.set(false);

        FreeStyleBuild secondBuild = project.scheduleBuild2(0).get();
        Assertions.assertEquals(Result.SUCCESS, secondBuild.getResult());
        j.assertLogContains("No updates.", secondBuild);
        Assertions.assertTrue(builderExecuted.get(), "Downstream build step should execute when allowEmptyCheckout is enabled and all builds are already processed");
        Assertions.assertNull(secondBuild.getAction(KojiEnvVarsAction.class), "KojiEnvVarsAction should not be attached on empty checkout");
        Assertions.assertTrue(secondBuild.getChangeSet().isEmptySet(), "ChangeLogSet should be empty on empty checkout");
    }

    @Test
    public void testEmptyCheckoutAllowedWithNonExistentPackageFails(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        KojiSCM scm = createNonExistentPackageScm(true);
        Assertions.assertTrue(scm.isAllowEmptyCheckout());
        project.setScm(scm);

        AtomicBoolean builderExecuted = new AtomicBoolean(false);
        project.getBuildersList().add(new RecordingTestBuilder(builderExecuted));

        FreeStyleBuild build = project.scheduleBuild2(0).get();
        Assertions.assertEquals(Result.FAILURE, build.getResult());
        j.assertLogContains("no matching builds found", build);
        Assertions.assertFalse(builderExecuted.get(), "Build step should not run when no matching builds exist at all");
        Assertions.assertNull(build.getAction(KojiEnvVarsAction.class));
    }

    @Test
    public void testEmptyCheckoutFailsByDefaultWhenAllBuildsProcessed(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        KojiSCM scm = createMatchingSingleBuildScm(false);
        Assertions.assertFalse(scm.isAllowEmptyCheckout());
        project.setScm(scm);

        AtomicBoolean builderExecuted = new AtomicBoolean(false);
        project.getBuildersList().add(new RecordingTestBuilder(builderExecuted));

        FreeStyleBuild firstBuild = project.scheduleBuild2(0).get();
        Assertions.assertEquals(Result.SUCCESS, firstBuild.getResult());

        File buildXml = new File(project.getRootDir(), Constants.BUILD_XML);
        Assertions.assertTrue(buildXml.delete(), "build.xml should exist after first build and be deleted");
        builderExecuted.set(false);

        FreeStyleBuild secondBuild = project.scheduleBuild2(0).get();
        Assertions.assertEquals(Result.FAILURE, secondBuild.getResult());
        j.assertLogContains("all matching builds have already been processed", secondBuild);
        Assertions.assertFalse(builderExecuted.get(), "Build step should not run when allowEmptyCheckout is false");
        Assertions.assertNull(secondBuild.getAction(KojiEnvVarsAction.class));
    }

    @Test
    public void testEmptyCheckoutFailsByDefaultWithNonExistentPackage(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        KojiSCM scm = createNonExistentPackageScm(false);
        Assertions.assertFalse(scm.isAllowEmptyCheckout());
        project.setScm(scm);

        AtomicBoolean builderExecuted = new AtomicBoolean(false);
        project.getBuildersList().add(new RecordingTestBuilder(builderExecuted));

        FreeStyleBuild build = project.scheduleBuild2(0).get();
        Assertions.assertEquals(Result.FAILURE, build.getResult());
        j.assertLogContains("no matching builds found", build);
        Assertions.assertFalse(builderExecuted.get(), "Build step should not run when empty checkout fails");
        Assertions.assertNull(build.getAction(KojiEnvVarsAction.class));
    }

    @Test
    public void testPollingAllowedReturnsNoChangesWhenAllBuildsProcessed(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        KojiSCM scm = createMatchingSingleBuildScm(true);
        project.setScm(scm);

        FreeStyleBuild firstBuild = project.scheduleBuild2(0).get();
        Assertions.assertEquals(Result.SUCCESS, firstBuild.getResult());

        FilePath workspace = j.jenkins.getWorkspaceFor(project);
        workspace.mkdirs();
        PollingResult result = scm.compareRemoteRevisionWith(
                project,
                j.createLocalLauncher(),
                workspace,
                TaskListener.NULL,
                new KojiRevisionState(null)
        );
        Assertions.assertEquals(PollingResult.NO_CHANGES, result);
        Assertions.assertFalse(result.hasChanges());
    }

    private static <T extends Throwable> T findCause(Throwable t, Class<T> type) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (type.isInstance(c)) {
                return type.cast(c);
            }
        }
        return null;
    }

    @Test
    public void testPollingAllowedThrowsWhenNoMatchingBuilds(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        KojiSCM scm = createNonExistentPackageScm(true);
        project.setScm(scm);

        FilePath workspace = j.jenkins.getWorkspaceFor(project);
        workspace.mkdirs();
        Exception ex = Assertions.assertThrows(Exception.class, () -> scm.compareRemoteRevisionWith(
                project,
                j.createLocalLauncher(),
                workspace,
                TaskListener.NULL,
                new KojiRevisionState(null)
        ));
        Assertions.assertNull(findCause(ex, NoNewBuildsException.class),
                "Zero matching builds should not be classified as NoNewBuildsException");
        RuntimeException cause = findCause(ex, RuntimeException.class);
        Assertions.assertNotNull(cause, "Expected RuntimeException in cause chain, got: " + ex);
        Assertions.assertTrue(cause.getMessage().contains("no matching builds found"),
                "Unexpected exception message: " + cause.getMessage());
    }

    @Test
    public void testPollingDefaultThrowsWhenAllBuildsProcessed(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        KojiSCM scm = createMatchingSingleBuildScm(false);
        project.setScm(scm);

        FreeStyleBuild firstBuild = project.scheduleBuild2(0).get();
        Assertions.assertEquals(Result.SUCCESS, firstBuild.getResult());

        FilePath workspace = j.jenkins.getWorkspaceFor(project);
        workspace.mkdirs();
        Exception ex = Assertions.assertThrows(Exception.class, () -> scm.compareRemoteRevisionWith(
                project,
                j.createLocalLauncher(),
                workspace,
                TaskListener.NULL,
                new KojiRevisionState(null)
        ));
        NoNewBuildsException cause = findCause(ex, NoNewBuildsException.class);
        Assertions.assertNotNull(cause, "Expected NoNewBuildsException in cause chain, got: " + ex);
        Assertions.assertTrue(cause.getMessage().contains("all matching builds have already been processed"),
                "Unexpected exception message: " + cause.getMessage());
    }

    @Test
    public void testPollingDefaultThrowsWhenNoMatchingBuilds(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        KojiSCM scm = createNonExistentPackageScm(false);
        project.setScm(scm);

        FilePath workspace = j.jenkins.getWorkspaceFor(project);
        workspace.mkdirs();
        Exception ex = Assertions.assertThrows(Exception.class, () -> scm.compareRemoteRevisionWith(
                project,
                j.createLocalLauncher(),
                workspace,
                TaskListener.NULL,
                new KojiRevisionState(null)
        ));
        Assertions.assertNull(findCause(ex, NoNewBuildsException.class),
                "Zero matching builds should not be classified as NoNewBuildsException");
        RuntimeException cause = findCause(ex, RuntimeException.class);
        Assertions.assertNotNull(cause, "Expected RuntimeException in cause chain, got: " + ex);
        Assertions.assertTrue(cause.getMessage().contains("no matching builds found"),
                "Unexpected exception message: " + cause.getMessage());
    }

    @Test
    public void testAllowEmptyCheckoutConfigRoundtrip(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject();
        KojiSCM scm = new KojiSCM(
                createKojiBuildProviders(),
                new RealKojiXmlRpcApi(
                        "java-1.8.0-openjdk",
                        "x86_64",
                        ".*",
                        "",
                        ""
                ),
                "rpms",
                true,
                false,
                10
        );
        scm.setAllowEmptyCheckout(true);
        project.setScm(scm);

        j.configRoundtrip(project);
        KojiSCM roundtripped = (KojiSCM) project.getScm();
        Assertions.assertTrue(roundtripped.isAllowEmptyCheckout());

        roundtripped.setAllowEmptyCheckout(false);
        j.configRoundtrip(project);
        KojiSCM roundtrippedFalse = (KojiSCM) project.getScm();
        Assertions.assertFalse(roundtrippedFalse.isAllowEmptyCheckout());
    }
}
