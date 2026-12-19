package com.recon.recon.classify;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(BankFeeSchedule.class)
class ClassifyConfig {
}
