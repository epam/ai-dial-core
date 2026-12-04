package com.epam.aidial.core.server;

import io.vertx.core.json.JsonObject;

/**
 * The same with org units on: what lies under no unit still needs the rules of every folder below it.
 */
public class PublicFolderRulesOrgUnitsApiTest extends PublicFolderRulesApiTest {

    @Override
    protected JsonObject additionalSettingsOverrides() {
        return new JsonObject().put("orgUnits", new JsonObject().put("enabled", true));
    }
}
