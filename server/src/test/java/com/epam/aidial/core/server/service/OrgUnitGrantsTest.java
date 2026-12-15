package com.epam.aidial.core.server.service;

import com.epam.aidial.core.server.data.orgunit.OrgUnit;
import com.epam.aidial.core.server.data.orgunit.OrgUnitList;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OrgUnitGrantsTest {

    private static final ResourceDescriptor UNIT_FILE = publicResource(ResourceTypes.FILE, "a.txt", "Acme");
    private static final ResourceDescriptor UNIT_FOLDER = new ResourceDescriptor(ResourceTypes.TOOL_SET, null, List.of("Acme"), "public", "public/", true);
    private static final ResourceDescriptor UNIT_MODEL = publicResource(ResourceTypes.MODEL, "m", "Acme");
    private static final ResourceDescriptor OUTSIDE_FILE = publicResource(ResourceTypes.FILE, "b.txt", "Other");
    private static final ResourceDescriptor PRIVATE_FILE = new ResourceDescriptor(ResourceTypes.FILE, "c.txt", List.of("Acme"), "bucket", "Users/u/", false);

    @Test
    void insideUnitsKeepsOnlyTheContentUnitsOwn() {
        assertEquals(Set.of(UNIT_FILE, UNIT_FOLDER), grants(true).insideUnits(Set.of(UNIT_FILE, UNIT_FOLDER, UNIT_MODEL, OUTSIDE_FILE, PRIVATE_FILE)));
    }

    @Test
    void insideUnitsIsEmptyWhileOrgUnitsAreOff() {
        assertEquals(Set.of(), grants(false).insideUnits(Set.of(UNIT_FILE, UNIT_FOLDER)));
    }

    private static OrgUnitGrants grants(boolean enabled) {
        OrgUnitService orgUnits = mock(OrgUnitService.class);
        when(orgUnits.isEnabled()).thenReturn(enabled);
        if (enabled) {
            when(orgUnits.getUnitList()).thenReturn(new OrgUnitList(Map.of("public/Acme/", new OrgUnit("1", "Acme", "admin", 0L))));
        }
        return new OrgUnitGrants(orgUnits);
    }

    private static ResourceDescriptor publicResource(ResourceTypes type, String name, String folder) {
        return new ResourceDescriptor(type, name, List.of(folder), "public", "public/", false);
    }
}
