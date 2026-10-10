package com.enterprise.openfinance.consentauthorization.infrastructure.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;


/**
 * Under the aws profile (the chart renders SPRING_PROFILES_ACTIVE=aws,kafka-*), startup
 * fails unless
 * <ul>
 *   <li>spring.datasource.url (and spring.flyway.url when set) carries exactly one
 *       sslmode=verify-full and exactly one sslrootcert equal to
 *       openfinance.transport-security.database-ca-bundle (JdbcTlsUrlPolicy), and no
 *       Hikari data-source property touches TLS;</li>
 *   <li>the Kafka producer and admin clients use security.protocol SASL_SSL (MSK IAM),
 *       or SSL with the kafka-strimzi profile (mutual TLS with the KafkaUser
 *       certificate).</li>
 * </ul>
 * It runs as a BeanFactoryPostProcessor, before the DataSource, Flyway or a Kafka client
 * exists, so nothing connects with weaker settings first. Tests and local runs do not
 * activate the aws profile.
 */
@Configuration(proxyBeanMethods = false)
@Profile(AwsTransportSecurityConfiguration.AWS_PROFILE)
public class AwsTransportSecurityConfiguration {

    static final String AWS_PROFILE = "aws";
    static final String CA_BUNDLE_PROPERTY = "openfinance.transport-security.database-ca-bundle";
    static final String DEFAULT_CA_BUNDLE = "/etc/fintechbankx/rds-ca/global-bundle.pem";

    @Bean
    static BeanFactoryPostProcessor awsTransportSecurityAssertion(Environment environment) {
        return beanFactory -> check(environment);
    }

    static void check(Environment environment) {
        // red skeleton: no check yet
    }
}
