package com.mycompany.entapp.snowman.infrastructure.rest.security;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.mycompany.entapp.snowman.infrastructure.rest.ClientSystemHttpConfiguration;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.handler.GracefulHandler;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.web.context.support.XmlWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.ECPublicKey;
import java.security.spec.X509EncodedKeySpec;

public class ComposeTestApplication {

    public static void main(String[] args) throws Exception {
        ClientSystemHttpConfiguration.disableAutomaticRetries();
        byte[] encodedKey = Files.readAllBytes(Path.of("/iap-public/signer.der"));
        ECPublicKey publicKey = (ECPublicKey) KeyFactory.getInstance("EC")
            .generatePublic(new X509EncodedKeySpec(encodedKey));
        String audience = System.getenv("IAP_AUDIENCE");
        if (audience == null || audience.isBlank()) {
            throw new IllegalStateException("Compose requires a test IAP audience");
        }
        var signingKeys = new ImmutableJWKSet<>(new JWKSet(new ECKey.Builder(Curve.P_256, publicKey).build()));

        var spring = new XmlWebApplicationContext();
        spring.setConfigLocation("classpath:/webapp/WEB-INF/SpringServlet-servlet.xml");
        spring.addBeanFactoryPostProcessor(factory -> {
            var registry = (BeanDefinitionRegistry) factory;
            registry.removeBeanDefinition("iapIdentity");
            registry.registerBeanDefinition("iapIdentity", new RootBeanDefinition(
                IapIdentity.class, () -> new IapIdentity(audience, "", signingKeys)));
        });

        var web = new ServletContextHandler("/");
        web.addServlet(new DispatcherServlet(spring), "/").setInitOrder(1);
        var server = new Server(Integer.parseInt(System.getenv("PORT")));
        server.setHandler(new GracefulHandler(web));
        server.setStopTimeout(8000);
        server.setStopAtShutdown(true);
        server.start();
        server.join();
    }
}
