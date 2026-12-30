package com.ecampus.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final AdminMenuInterceptor adminMenuInterceptor;

    public WebMvcConfig(AdminMenuInterceptor adminMenuInterceptor) {
        this.adminMenuInterceptor = adminMenuInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(adminMenuInterceptor)
                .addPathPatterns("/admin/**");
    }
}
