package com.epam.aidial.core.server;

/**
 * Org units off: the read rules decide every public folder.
 */
public class PublicFolderRulesApiTest extends BasePublicFolderRulesApiTest {

    @Override
    boolean isOrgUnitsOn() {
        return false;
    }
}
