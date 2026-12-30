package com.adrian.entrascimsetup.setup;

import static org.assertj.core.api.Assertions.assertThat;

import com.adrian.entrascimsetup.setup.AppRoleSelector.SelectedRole;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class AppRoleSelectorTest {

    private static final AppRole INTERNAL = role("internal", null, "msiam_access");

    private final AppRoleSelector selector = new AppRoleSelector();

    @Test
    void picksUserFromTheRolesOfARealNonGalleryApp() {
        AppRole user = role("user", null, "User");

        for (List<AppRole> anyOrder : List.of(List.of(user, INTERNAL), List.of(INTERNAL, user))) {
            SelectedRole selected = selector.select(anyOrder);
            assertThat(selected.appRoleId()).isEqualTo("user");
            assertThat(selected.displayName()).isEqualTo("User");
            assertThat(selected.selectionReason()).contains("named 'User'");
        }
    }

    @Test
    void prefersUserOverAnEarlierRoleAndIgnoresCase() {
        assertThat(selector.select(List.of(role("admin", "admin", "Admin"), role("user", null, "USER"))).appRoleId())
                .isEqualTo("user");
        assertThat(selector.select(List.of(role("admin", "admin", "Admin"), role("std", "user", "Standard")))
                .appRoleId()).isEqualTo("std");
    }

    @Test
    void picksARenamedRole() {
        SelectedRole selected = selector.select(List.of(INTERNAL, role("member", null, "Member")));

        assertThat(selected.appRoleId()).isEqualTo("member");
        assertThat(selected.selectionReason()).contains("first enabled role");
    }

    @Test
    void skipsRolesThatAreDisabledOrNotForUsers() {
        AppRole disabled = new AppRole("disabled", null, "User", false, List.of("User"));
        AppRole forApps = new AppRole("for-apps", null, "User", true, List.of("Application"));
        AppRole incomplete = new AppRole("incomplete", null, null, null, null);
        AppRole usable = new AppRole("usable", null, "Member", true, List.of("Application", "user"));

        assertThat(selector.select(List.of(disabled, forApps, incomplete, usable)).appRoleId()).isEqualTo("usable");
    }

    @Test
    void fallsBackToDefaultAccessWhenThereIsNoUsableRole() {
        AppRole internalByValue = role("internal-2", "MSIAM_ACCESS", "Something");
        AppRole disabled = new AppRole("disabled", null, "User", false, List.of("User"));

        for (List<AppRole> roles : Arrays.asList(null, List.<AppRole>of(), List.of(INTERNAL, internalByValue, disabled))) {
            SelectedRole selected = selector.select(roles);
            assertThat(selected.appRoleId()).isEqualTo("00000000-0000-0000-0000-000000000000");
            assertThat(selected.selectionReason()).contains("no enabled role");
        }
    }

    private static AppRole role(String id, String value, String displayName) {
        return new AppRole(id, value, displayName, true, List.of("User"));
    }
}
