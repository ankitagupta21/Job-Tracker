package com.jobtracker.backend.privacy;

import com.jobtracker.backend.ai.OllamaService;
import com.jobtracker.backend.gmail.GmailService;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLConnection;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Keeps the app's network code in the few classes that go through {@link EgressPolicy}.
 * If any other class starts making HTTP or socket connections, this fails the build, so a
 * new outgoing connection has to be a deliberate, reviewed change to this rule.
 */
class NetworkAccessArchTest {

    /** The only classes allowed to create network clients; each one applies EgressPolicy. */
    private static final String[] APPROVED = {
            EgressCheckedHttp.class.getName(),
            GmailService.class.getName(),
            OllamaService.class.getName(),
    };

    private static JavaClasses appClasses;

    @BeforeAll
    static void importAppClasses() {
        appClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.jobtracker.backend");
    }

    @Test
    void onlyApprovedClassesUseHttpClients() {
        ArchRule rule = noClasses()
                .that().doNotHaveFullyQualifiedName(APPROVED[0])
                .and().doNotHaveFullyQualifiedName(APPROVED[1])
                .and().doNotHaveFullyQualifiedName(APPROVED[2])
                .should().dependOnClassesThat().resideInAnyPackage(
                        "java.net.http..",                              // Java's HttpClient
                        "org.springframework.web.client..",             // RestTemplate, RestClient
                        "org.springframework.web.reactive.function.client..", // WebClient
                        "org.springframework.http.client..",            // Spring's low-level HTTP
                        "com.google.api.client.http..",                 // Google's HTTP transport
                        "org.apache.hc..", "org.apache.http..", "okhttp3..")
                .because("outgoing connections must go through EgressPolicy (see EgressCheckedHttp)");
        rule.check(appClasses);
    }

    @Test
    void onlyApprovedClassesOpenSocketsOrUrlConnections() {
        ArchRule rule = noClasses()
                .that().doNotHaveFullyQualifiedName(APPROVED[0])
                .should().dependOnClassesThat().belongToAnyOf(
                        Socket.class, ServerSocket.class, DatagramSocket.class,
                        URLConnection.class, HttpURLConnection.class)
                .orShould().callMethod(URL.class, "openConnection")
                .orShould().callMethod(URL.class, "openStream")
                .because("raw network access would bypass EgressPolicy");
        rule.check(appClasses);
    }
}
