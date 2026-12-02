package com.mycompany.entapp.snowman.infrastructure.rest.security;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.mycompany.entapp.snowman.EnterpriseApplication;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.ECPublicKey;
import java.security.spec.X509EncodedKeySpec;

public class ComposeTestApplication implements BeanFactoryPostProcessor {

    public static void main(String[] args) throws Exception {
        EnterpriseApplication.main(args);
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory factory) {
        var registry = (BeanDefinitionRegistry) factory;
        registry.removeBeanDefinition("iapIdentity");
        registry.registerBeanDefinition("iapIdentity", new RootBeanDefinition(
            IapIdentity.class, () -> localIdentity(factory)));
    }

    private static IapIdentity localIdentity(ConfigurableListableBeanFactory factory) {
        try {
            byte[] encodedKey = Files.readAllBytes(Path.of("/iap-public/signer.der"));
            ECPublicKey publicKey = (ECPublicKey) KeyFactory.getInstance("EC")
                .generatePublic(new X509EncodedKeySpec(encodedKey));
            var signingKeys = new ImmutableJWKSet<>(new JWKSet(new ECKey.Builder(Curve.P_256, publicKey).build()));
            String audience = factory.resolveEmbeddedValue("${iap.audience}");
            if (audience == null || audience.isBlank()) {
                throw new IllegalStateException("Compose requires a test IAP audience");
            }
            return new IapIdentity(audience, factory.resolveEmbeddedValue("${iap.adminSubjects}"), signingKeys);
        } catch (Exception e) {
            throw new BeanCreationException("iapIdentity", "Cannot configure the Compose-only verifier", e);
        }
    }
}
