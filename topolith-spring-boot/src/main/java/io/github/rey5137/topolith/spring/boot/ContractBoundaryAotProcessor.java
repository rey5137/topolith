package io.github.rey5137.topolith.spring.boot;

import java.util.ArrayList;
import java.util.List;

import org.springframework.aot.hint.support.ClassHintUtils;
import org.springframework.beans.factory.aot.BeanRegistrationAotContribution;
import org.springframework.beans.factory.aot.BeanRegistrationAotProcessor;
import org.springframework.beans.factory.config.SmartInstantiationAwareBeanPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RegisteredBean;
import org.springframework.core.OrderComparator;

/** Predicts the boundary after the ordered proxy processors without changing JVM post-processor registration. */
final class ContractBoundaryAotProcessor implements BeanRegistrationAotProcessor {
    @Override
    public BeanRegistrationAotContribution processAheadOfTime(RegisteredBean bean) {
        var factory = bean.getBeanFactory();
        if (!factory.containsSingleton(TopologyResolver.RESOLUTION_BEAN)) {
            return null;
        }
        // Inner providers have no top-level name; Spring supplies their concrete definition type directly.
        Class<?> type = bean.isInnerBean() ? bean.getBeanClass() : factory.getType(bean.getBeanName());
        if (type == null) {
            return null;
        }
        if (!bean.isInnerBean()) {
            List<SmartInstantiationAwareBeanPostProcessor> predictors = new ArrayList<>();
            for (String name : factory.getBeanNamesForType(
                    SmartInstantiationAwareBeanPostProcessor.class, true, false)) {
                predictors.add(factory.getBean(name, SmartInstantiationAwareBeanPostProcessor.class));
            }
            if (factory instanceof DefaultListableBeanFactory listable && listable.getDependencyComparator() != null) {
                predictors.sort(listable.getDependencyComparator());
            } else {
                OrderComparator.sort(predictors);
            }
            // Named-bean predictors require a top-level definition; replay their order, including ByValue.
            for (var predictor : predictors) {
                type = predictor.determineBeanType(type, bean.getBeanName());
            }
        }
        Class<?> proxy = new ContractTransactionBoundary(factory).determineBeanType(type, bean.getBeanName());
        if (proxy == type) {
            return null;
        }
        return (generation, code) -> ClassHintUtils.registerProxyIfNecessary(proxy, generation.getRuntimeHints());
    }
}
