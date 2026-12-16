package com.enterprise.openfinance.consentauthorization.infrastructure.account;

import com.enterprise.openfinance.consentauthorization.domain.exception.AccountDirectoryUnavailableException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Real HTTP against a local stub directory: 200 owned, 404 not owned, anything else fails closed. */
class DirectoryAccountOwnershipAdapterTest {

    private HttpServer server;
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile long delayMillis = 0;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().getRawPath());
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private DirectoryAccountOwnershipAdapter adapter(Duration timeout) {
        return new DirectoryAccountOwnershipAdapter(HttpClient.newHttpClient(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/account-directory/"), timeout);
    }

    @Test
    void ownedWhenTheDirectoryAnswers200AndTheIdsArePathEncoded() {
        status = 200;

        assertThat(adapter(Duration.ofSeconds(2)).isOwnedBy("CUST 1", "ACC/1")).isTrue();
        assertThat(paths).containsExactly("/account-directory/customers/CUST%201/accounts/ACC%2F1");
    }

    @Test
    void notOwnedWhenTheDirectoryAnswers404() {
        status = 404;

        assertThat(adapter(Duration.ofSeconds(2)).isOwnedBy("CUST-1", "ACC-9")).isFalse();
    }

    @Test
    void anyOtherAnswerFailsClosed() {
        status = 500;

        assertThatThrownBy(() -> adapter(Duration.ofSeconds(2)).isOwnedBy("CUST-1", "ACC-1"))
                .isInstanceOf(AccountDirectoryUnavailableException.class)
                .hasMessage("account directory answered HTTP 500");
    }

    @Test
    void aTimeoutFailsClosed() {
        delayMillis = 1500;

        // Depending on the JDK and on when the timer fires, the client throws
        // HttpTimeoutException or its subclass HttpConnectTimeoutException. The adapter
        // drops the cause on purpose (it can echo the ids), so the type is checked through
        // the class name it keeps: any java.net.http HttpTimeoutException passes.
        assertThatThrownBy(() -> adapter(Duration.ofMillis(200)).isOwnedBy("CUST-1", "ACC-1"))
                .isInstanceOf(AccountDirectoryUnavailableException.class)
                .satisfies(e -> assertThat(HttpTimeoutException.class).isAssignableFrom(transportExceptionType(e)));
    }

    @Test
    void aConnectTimeoutFailsClosed() throws Exception {
        HttpClient connectTimingOut = mock(HttpClient.class);
        when(connectTimingOut.send(any(), any())).thenThrow(new HttpConnectTimeoutException("HTTP connect timed out"));
        DirectoryAccountOwnershipAdapter adapter = new DirectoryAccountOwnershipAdapter(
                connectTimingOut, URI.create("http://directory"), Duration.ofMillis(200));

        assertThatThrownBy(() -> adapter.isOwnedBy("CUST-1", "ACC-1"))
                .isInstanceOf(AccountDirectoryUnavailableException.class)
                .satisfies(e -> assertThat(HttpTimeoutException.class).isAssignableFrom(transportExceptionType(e)));
    }

    private static Class<?> transportExceptionType(Throwable e) throws ClassNotFoundException {
        Matcher name = Pattern.compile("^account directory unreachable \\((\\w+)\\)$").matcher(e.getMessage());
        assertThat(name.matches()).as("message names the transport exception: %s", e.getMessage()).isTrue();
        return Class.forName("java.net.http." + name.group(1));
    }

    @Test
    void anUnreachableDirectoryFailsClosed() {
        server.stop(0);

        assertThatThrownBy(() -> adapter(Duration.ofMillis(500)).isOwnedBy("CUST-1", "ACC-1"))
                .isInstanceOf(AccountDirectoryUnavailableException.class);
    }

    @Test
    void transportErrorsNeverCarryTheCustomerOrAccountIdIntoExceptionMessages() throws Exception {
        HttpClient failing = mock(HttpClient.class);
        when(failing.send(any(), any())).thenThrow(
                new IOException("GET http://directory/customers/CUST-SECRET-7/accounts/ACC-SECRET-9 failed"));
        DirectoryAccountOwnershipAdapter adapter = new DirectoryAccountOwnershipAdapter(
                failing, URI.create("http://directory"), Duration.ofSeconds(1));

        assertThatThrownBy(() -> adapter.isOwnedBy("CUST-SECRET-7", "ACC-SECRET-9"))
                .isInstanceOf(AccountDirectoryUnavailableException.class)
                .hasMessage("account directory unreachable (IOException)")
                .satisfies(e -> {
                    java.io.StringWriter out = new java.io.StringWriter();
                    e.printStackTrace(new java.io.PrintWriter(out));
                    assertThat(out.toString()).doesNotContain("CUST-SECRET-7").doesNotContain("ACC-SECRET-9");
                });
    }

    @Test
    void directoryModeNeedsABaseUrl() {
        assertThatThrownBy(() -> new DirectoryAccountOwnershipAdapter(HttpClient.newHttpClient(), null, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("directory.base-url is required");
    }

    @Test
    void trustedChannelAcceptsTheFirstPartySelectionButNeverABlankId() {
        TrustedChannelAccountOwnershipAdapter trusted = new TrustedChannelAccountOwnershipAdapter();

        assertThat(trusted.isOwnedBy("CUST-1", "ACC-1")).isTrue();
        assertThat(trusted.isOwnedBy("CUST-1", " ")).isFalse();
        assertThat(trusted.isOwnedBy(null, "ACC-1")).isFalse();
    }
}
