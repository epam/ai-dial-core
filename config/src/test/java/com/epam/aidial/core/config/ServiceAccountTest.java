package com.epam.aidial.core.config;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServiceAccountTest {

    private static final String ID = "sa-3f2c9e1a-0000-4000-8000-000000000001";

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void testIdPattern() {
        assertTrue(ServiceAccount.isId(ID));
        assertFalse(ServiceAccount.isId(null));
        assertFalse(ServiceAccount.isId(""));
        assertFalse(ServiceAccount.isId("imf"));
        assertFalse(ServiceAccount.isId("sa-1234"));
        assertFalse(ServiceAccount.isId("sa-3F2C9E1A-0000-4000-8000-000000000001"));
        assertFalse(ServiceAccount.isId(ID + "/x"));
        assertFalse(ServiceAccount.isId(ID + "\n"));
        assertFalse(ServiceAccount.isId("x" + ID));
        assertFalse(ServiceAccount.isId("keys/" + ID));
    }

    @Test
    void testGeneratedIdMatchesPatternAndDiffers() {
        String first = ServiceAccount.newId();
        String second = ServiceAccount.newId();

        assertTrue(ServiceAccount.isId(first));
        assertTrue(ServiceAccount.isId(second));
        assertFalse(first.equals(second));
    }

    @Test
    void testRecordBindsItsSixFields() throws Exception {
        String json = """
                {"id": "%s", "displayName": "IMF", "owner": "a@b.c", "roles": ["imf-api"], "disabled": true, "description": "d"}
                """.formatted(ID);

        ServiceAccount account = mapper.readValue(json, ServiceAccount.class);

        assertEquals(ID, account.getId());
        assertEquals("IMF", account.getDisplayName());
        assertEquals("a@b.c", account.getOwner());
        assertEquals(List.of("imf-api"), account.getRoles());
        assertTrue(account.isDisabled());
        assertEquals("d", account.getDescription());
    }

    @Test
    void testDisabledDefaultsToFalseAndOptionalFieldsAreOmitted() throws Exception {
        ServiceAccount account = mapper.readValue("{}", ServiceAccount.class);

        assertFalse(account.isDisabled());
        assertNull(account.getRoles());
        assertEquals("{\"disabled\":false}", mapper.writeValueAsString(account));
    }

    @Test
    void testUnknownFieldIsRefused() {
        assertThrows(JsonMappingException.class, () -> mapper.readValue("{\"project\": \"IMF\"}", ServiceAccount.class));
    }

    @Test
    void testFieldOfAnotherTypeIsRefused() {
        assertThrows(JsonMappingException.class, () -> mapper.readValue("{\"roles\": \"imf-api\"}", ServiceAccount.class));
    }

    @Test
    void testKeyIdPrefixFollowsTheBucket() {
        assertEquals("keys/platform/", Key.ID_PREFIX);
        assertEquals("keys/platform/", Key.idPrefix("platform"));
        assertEquals("keys/" + ID + "/", Key.idPrefix(ID));
    }
}
