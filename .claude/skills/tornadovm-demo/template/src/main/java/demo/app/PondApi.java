package demo.app;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/** Facts for the page, for run.sh and for check-demo.sh. */
@Path("/api")
public class PondApi {

    /** {@code gpuMillis} is 0 until the GPU has answered. */
    public record Server(String version, int java, long startMillis, long gpuMillis, boolean aotCache) {
    }

    private static volatile long startMillis;

    @Inject
    Pond pond;

    @ConfigProperty(name = "quarkus.http.port")
    int port;

    void started(@Observes StartupEvent event) {
        startMillis = Start.millis();
        Logger.getLogger("Quarkus").infof("Quarkus started in %d ms, open http://localhost:%d", startMillis, port);
    }

    @GET
    @Path("/server")
    public Server server() {
        return new Server(Quarkus.class.getPackage().getImplementationVersion(), Runtime.version().feature(), startMillis, pond.gpuMillis(), Start.AOT_CACHE);
    }

    @GET
    @Path("/status")
    public Pond.Status status() {
        return pond.status();
    }

    /** The kernels as they are in the source, for "Show the code". */
    @GET
    @Path("/code")
    public String code() {
        try (var in = PondApi.class.getResourceAsStream("/code/Waves.java")) {
            String all = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return all.substring(all.indexOf('\n', all.indexOf("// tag::kernels")) + 1, all.indexOf("// end::kernels")).stripTrailing().stripIndent();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
