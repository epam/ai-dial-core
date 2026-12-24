package com.epam.aidial.core.server;

/**
 * The same with org units on: what lies under no unit still needs the rules of every folder below it.
 */
public class PublicFolderRulesOrgUnitsApiTest extends BasePublicFolderRulesApiTest {

    @Override
    boolean isOrgUnitsOn() {
        return true;
    }
}
