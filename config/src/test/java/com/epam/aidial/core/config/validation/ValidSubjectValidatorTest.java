package com.epam.aidial.core.config.validation;

import com.epam.aidial.core.config.Rule;
import jakarta.validation.ConstraintValidatorContext;
import org.hibernate.validator.constraintvalidation.HibernateConstraintValidatorContext;
import org.hibernate.validator.constraintvalidation.HibernateConstraintViolationBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ValidSubjectValidatorTest {

    private ValidSubjectValidator validator;

    @Mock
    private ConstraintValidatorContext context;
    @Mock
    private HibernateConstraintValidatorContext hibernateContext;
    @Mock
    private HibernateConstraintViolationBuilder constraintViolationBuilder;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(context.unwrap(HibernateConstraintValidatorContext.class)).thenReturn(hibernateContext);
        when(hibernateContext.addMessageParameter(any(), any())).thenReturn(hibernateContext);
        when(hibernateContext.buildConstraintViolationWithTemplate(any())).thenReturn(constraintViolationBuilder);
        validator = new ValidSubjectValidator();
    }

    private static Rule rule(String source, Rule.Function function, String... targets) {
        Rule rule = new Rule();
        rule.setSource(source);
        rule.setFunction(function);
        rule.setTargets(List.of(targets));
        return rule;
    }

    @Test
    void acceptsNull() {
        assertTrue(validator.isValid(null, context));
    }

    @Test
    void acceptsEmptyList() {
        assertTrue(validator.isValid(List.of(), context));
    }

    @Test
    void acceptsValidRules() {
        assertTrue(validator.isValid(List.of(rule("roles", Rule.Function.EQUAL, "legal"),
                rule("user_name", Rule.Function.REGEX, "test-user.*")), context));
        verify(context, never()).unwrap(any());
    }

    @Test
    void rejectsRuleWithoutSource() {
        assertFalse(validator.isValid(List.of(rule(null, Rule.Function.EQUAL, "test-user")), context));
        verify(hibernateContext).addMessageParameter("error", "every subject rule needs a source");
    }

    @Test
    void passesTheAdminTextAsParameter() {
        assertFalse(validator.isValid(List.of(rule("#{x}${y}", Rule.Function.REGEX, "(")), context));
        // a parameter's value is not read as a template, so neither EL form is evaluated
        verify(hibernateContext).addMessageParameter("error", "subject rule REGEX on '#{x}${y}' has an invalid pattern '('");
        verify(hibernateContext).buildConstraintViolationWithTemplate("{error}");
    }
}
