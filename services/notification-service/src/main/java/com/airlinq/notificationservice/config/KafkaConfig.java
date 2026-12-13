package com.airlinq.notificationservice.config;

import com.airlinq.notificationservice.event.PaymentEvent;
import com.airlinq.notificationservice.exception.RecipientNotYetKnownException;
import com.airlinq.notificationservice.service.NotificationService;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class KafkaConfig {

    @Bean
    ConsumerRecordRecoverer notificationRecoverer(KafkaTemplate<?, ?> kafkaTemplate, JsonMapper jsonMapper,
                                                  NotificationService notificationService,
                                                  @Value("${spring.kafka.consumer.group-id}") String groupId) {
        DeadLetterPublishingRecoverer deadLetter = new DeadLetterPublishingRecoverer(kafkaTemplate,
                (record, exception) -> new TopicPartition(record.topic() + "." + groupId + ".DLT", -1));

        return (record, exception) -> {
            if (causedBy(exception, RecipientNotYetKnownException.class)) {
                notificationService.handlePaymentEventWithFallbackRecipient(
                        jsonMapper.readValue((String) record.value(), PaymentEvent.class));
                return;
            }
            deadLetter.accept(record, exception);
        };
    }

    @Bean
    CommonErrorHandler kafkaErrorHandler(ConsumerRecordRecoverer notificationRecoverer) {
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(6);
        backOff.setInitialInterval(1000);
        backOff.setMultiplier(2);
        backOff.setMaxInterval(30000);

        DefaultErrorHandler errorHandler = new DefaultErrorHandler(notificationRecoverer, backOff);
        errorHandler.addNotRetryableExceptions(JacksonException.class);
        return errorHandler;
    }

    private static boolean causedBy(Throwable exception, Class<? extends Throwable> type) {
        for (Throwable current = exception; current != null; current = current.getCause()) {
            if (type.isInstance(current)) return true;
        }
        return false;
    }
}
