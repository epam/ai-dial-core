package com.epam.aidial.core.server.encryption;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

public class EncryptedArgumentsStamperTest {

    private static final String STAMP = EncryptedContentAffinityUtil.buildContentStamp("upstream-a", "deploy-x");

    private static EncryptedArgumentsStamper stamper(String... parameters) {
        return new EncryptedArgumentsStamper(Set.of(parameters), "upstream-a", "deploy-x");
    }

    @Test
    void stampsTopLevelStringValueOfEncryptedParameter() {
        String arguments = "{\"message\":\"CIPHER\",\"task_name\":\"child\"}";

        assertEquals("{\"message\":\"" + STAMP + "CIPHER\",\"task_name\":\"child\"}", stamper("message").stamp(arguments));
    }

    @Test
    void stampsSeveralParametersAndKeepsWhitespace() {
        String arguments = "{ \"a\" : \"X\",\n \"b\":\t\"Y\" }";

        assertEquals("{ \"a\" : \"" + STAMP + "X\",\n \"b\":\t\"" + STAMP + "Y\" }", stamper("a", "b").stamp(arguments));
    }

    @Test
    void leavesOtherParametersNestedValuesAndNonStringValues() {
        String arguments = "{\"other\":\"message\",\"nested\":{\"message\":\"N\"},\"list\":[\"message\"],\"message\":42}";
        EncryptedArgumentsStamper stamper = stamper("message");

        assertSame(arguments, stamper.stamp(arguments));
    }

    @Test
    void escapedQuotesDoNotEndStrings() {
        String arguments = "{\"text\":\"say \\\"message\\\":\\\"x\\\"\",\"message\":\"C\\\"D\"}";

        assertEquals("{\"text\":\"say \\\"message\\\":\\\"x\\\"\",\"message\":\"" + STAMP + "C\\\"D\"}", stamper("message").stamp(arguments));
    }

    @Test
    void anySplitIntoChunksGivesTheSameText() {
        String arguments = "{\"task_name\":\"child\",\"nested\":{\"message\":\"no\"},\"message\":\"CIPHER\\\"X\",\"n\":1}";
        String expected = stamper("message").stamp(arguments);
        for (int first = 0; first <= arguments.length(); first++) {
            for (int second = first; second <= arguments.length(); second++) {
                EncryptedArgumentsStamper stamper = stamper("message");
                String joined = stamper.stamp(arguments.substring(0, first))
                        + stamper.stamp(arguments.substring(first, second))
                        + stamper.stamp(arguments.substring(second));
                assertEquals(expected, joined, "split at " + first + " and " + second);
            }
        }
    }

    @Test
    void restartStartsAnotherText() {
        EncryptedArgumentsStamper stamper = stamper("message");
        stamper.stamp("{\"message\":\"CIP");

        assertEquals("{\"message\":\"" + STAMP + "CIPHER\"}", stamper.restart().stamp("{\"message\":\"CIPHER\"}"));
    }

    @Test
    void escapedMarkedKeyIsStamped() {
        String arguments = "{\"mess\\u0061ge\":\"CIPHER\"}";

        assertEquals("{\"mess\\u0061ge\":\"" + STAMP + "CIPHER\"}", stamper("message").stamp(arguments));
    }

    @Test
    void keyWithInvalidEscapeIsPassedThrough() {
        // EncryptedToolParameters gives the stamper a TreeSet, which rejects null
        EncryptedArgumentsStamper stamper = new EncryptedArgumentsStamper(new TreeSet<>(Set.of("message")), "upstream-a", "deploy-x");
        String arguments = "{\"a\\q\":\"x\",\"message\":\"C\"}";

        assertEquals("{\"a\\q\":\"x\",\"message\":\"" + STAMP + "C\"}", stamper.stamp(arguments));
    }

    @Test
    void writtenKeyEqualToMarkedNameButDecodingToAnotherIsNotStamped() {
        // the marked name has two backslashes; the member written with them decodes to a name with one
        EncryptedArgumentsStamper stamper = new EncryptedArgumentsStamper(new TreeSet<>(Set.of("a\\\\b")), "upstream-a", "deploy-x");
        String arguments = "{\"a\\\\b\":\"x\"}";

        assertSame(arguments, stamper.stamp(arguments));
    }
}
