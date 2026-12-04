package com.epam.aidial.core.config.validation;

import com.epam.aidial.core.config.Rule;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import org.hibernate.validator.constraintvalidation.HibernateConstraintValidatorContext;

import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public class ValidSubjectValidator implements ConstraintValidator<ValidSubject, List<Rule>> {

    @Override
    public boolean isValid(List<Rule> value, ConstraintValidatorContext context) {
        if (value == null || value.isEmpty()) {
            return true;
        }
        String error = validate(value);
        if (error == null) {
            return true;
        }
        context.disableDefaultConstraintViolation();
        // the message quotes the admin's source and pattern: pass it as a parameter, which is not read as a template
        context.unwrap(HibernateConstraintValidatorContext.class)
                .addMessageParameter("error", error)
                .buildConstraintViolationWithTemplate("{error}")
                .addConstraintViolation();
        return false;
    }

    static String validate(List<Rule> rules) {
        for (Rule rule : rules) {
            if (rule == null || rule.getSource() == null || rule.getSource().isBlank()) {
                return "every subject rule needs a source";
            }
            if (rule.getFunction() == null) {
                return "every subject rule needs a function";
            }
            boolean needsTargets = rule.getFunction() != Rule.Function.TRUE && rule.getFunction() != Rule.Function.FALSE;
            if (needsTargets && (rule.getTargets() == null || rule.getTargets().isEmpty()
                    || rule.getTargets().stream().anyMatch(target -> target == null || target.isEmpty()))) {
                return "subject rule " + rule.getFunction() + " on '" + rule.getSource() + "' needs non-empty targets";
            }
            if (rule.getFunction() == Rule.Function.REGEX) {
                for (String target : rule.getTargets()) {
                    try {
                        Pattern.compile(target);
                    } catch (PatternSyntaxException e) {
                        return "subject rule REGEX on '" + rule.getSource() + "' has an invalid pattern '" + target + "'";
                    }
                }
            }
        }
        return null;
    }
}
