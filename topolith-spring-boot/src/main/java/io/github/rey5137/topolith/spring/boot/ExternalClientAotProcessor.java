package io.github.rey5137.topolith.spring.boot;

import java.util.function.Predicate;

import org.springframework.aot.generate.GenerationContext;
import org.springframework.beans.factory.aot.BeanRegistrationAotContribution;
import org.springframework.beans.factory.aot.BeanRegistrationAotProcessor;
import org.springframework.beans.factory.aot.BeanRegistrationCode;
import org.springframework.beans.factory.aot.BeanRegistrationCodeFragments;
import org.springframework.beans.factory.aot.BeanRegistrationCodeFragmentsDecorator;
import org.springframework.beans.factory.support.RegisteredBean;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.javapoet.CodeBlock;

/**
 * Keeps the HTTP service group attribute on an external or loopback module's generated client definition: AOT code
 * drops every attribute, and without it TL0007 cannot tell the client from a bean the module declares (R-AOT-01).
 */
final class ExternalClientAotProcessor implements BeanRegistrationAotProcessor {
    static final String GROUP_ATTRIBUTE = "httpServiceGroupName";

    @Override
    public BeanRegistrationAotContribution processAheadOfTime(RegisteredBean bean) {
        var factory = bean.getBeanFactory();
        if (!(bean.getMergedBeanDefinition().getAttribute(GROUP_ATTRIBUTE) instanceof String group)
                || !factory.containsSingleton(TopologyResolver.RESOLUTION_BEAN)) {
            return null;
        }
        var topology = factory.getBean(TopologyResolver.RESOLUTION_BEAN, TopologyResolver.Resolution.class)
                .topology();
        if (!ExternalHttpServicesRegistrar.clientModules(topology).contains(group)) {
            return null;
        }
        return BeanRegistrationAotContribution.withCustomCodeFragments(GroupAttribute::new);
    }

    private static final class GroupAttribute extends BeanRegistrationCodeFragmentsDecorator {
        GroupAttribute(BeanRegistrationCodeFragments delegate) {
            super(delegate);
        }

        @Override
        public CodeBlock generateSetBeanDefinitionPropertiesCode(GenerationContext generation,
                BeanRegistrationCode code, RootBeanDefinition definition, Predicate<String> attributeFilter) {
            return super.generateSetBeanDefinitionPropertiesCode(generation, code, definition,
                    attributeFilter.or(GROUP_ATTRIBUTE::equals));
        }
    }
}
