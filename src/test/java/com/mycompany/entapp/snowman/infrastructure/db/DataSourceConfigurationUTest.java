package com.mycompany.entapp.snowman.infrastructure.db;

import com.mchange.v2.c3p0.ComboPooledDataSource;
import org.junit.Test;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;
import org.springframework.core.io.ClassPathResource;

import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DataSourceConfigurationUTest {

    @Test
    public void applicationContextConfiguresBoundedC3p0DataSource() {
        GenericApplicationContext context = new GenericApplicationContext();
        try {
            Properties properties = new Properties();
            properties.setProperty("jdbc.driverClassName", "org.h2.Driver");
            properties.setProperty("jdbc.url", "jdbc:h2:mem:datasource-config");
            properties.setProperty("jdbc.username", "sa");
            properties.setProperty("jdbc.password", "");
            properties.setProperty("jdbc.pool.minSize", "1");
            properties.setProperty("jdbc.pool.maxSize", "20");
            properties.setProperty("jdbc.pool.checkoutTimeoutMillis", "5000");
            properties.setProperty("jdbc.pool.maxIdleTimeSeconds", "300");
            properties.setProperty("jdbc.pool.acquireRetryAttempts", "3");
            properties.setProperty("jdbc.pool.idleTestPeriodSeconds", "60");
            properties.setProperty("hibernate.hbm2ddl.auto", "none");
            properties.setProperty("hibernate.dialect", "org.hibernate.dialect.H2Dialect");

            PropertySourcesPlaceholderConfigurer placeholders = new PropertySourcesPlaceholderConfigurer();
            placeholders.setProperties(properties);
            context.addBeanFactoryPostProcessor(placeholders);

            XmlBeanDefinitionReader reader = new XmlBeanDefinitionReader(context);
            reader.loadBeanDefinitions(new ClassPathResource("META-INF/application-context-db.xml"));
            for (String beanName : context.getBeanFactory().getBeanDefinitionNames()) {
                context.getBeanFactory().getBeanDefinition(beanName).setLazyInit(true);
            }
            context.refresh();

            Object dataSource = context.getBean("dataSource");
            assertTrue(dataSource instanceof ComboPooledDataSource);
            ComboPooledDataSource pooledDataSource = (ComboPooledDataSource) dataSource;
            assertEquals(20, pooledDataSource.getMaxPoolSize());
            assertEquals(5000, pooledDataSource.getCheckoutTimeout());
        } finally {
            context.close();
        }
    }
}
