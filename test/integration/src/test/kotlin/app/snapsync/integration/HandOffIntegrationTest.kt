@file:OptIn(ShowsInvite::class)

package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.Seen
import app.snapsync.control.behaviour.behaviour
import app.snapsync.domain.request.OwnPage
import app.snapsync.format.OwnPageText
import app.snapsync.levers.PhotoGrant
import app.snapsync.levers.WorldEvent
import app.snapsync.ui.state.AppLink
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.ShowsInvite
import app.snapsync.ui.state.UiIntent
import java.net.URLDecoder
import kotlin.test.Test

/**
 * **The taps that hand the person to the platform's own UI** — the invite's share sheet, a link out of the app, the
 * app's Settings page, the limited-library picker: each reaches the platform with what the screen shows, and the app
 * keeps nothing of the hand-off. A device host cannot drive these (only a finger brings the person back); here the
 * platform's UI records what it was handed.
 *
 * And the upload extension's end of an invocation, which the operating system reports and the extension only records.
 */
class HandOffIntegrationTest {

    @Test
    @Verifies(
        spec = "invite-link",
        requirement = "The joined screen offers the invite until the event's photos are deleted",
    )
    @Verifies(
        spec = "invite-link",
        requirement = "An encrypted event's invite may carry its name for previews",
        scenario = "An encrypted event's invite carries its key",
    )
    fun sharing_the_invite_hands_the_share_sheet_the_invite_the_screen_shows_named_for_previews() = behaviour {
        lateinit var joined: Seen<Layer.Joined>
        given {
            createdEvent()
            step("joined", act = { confirmJoin() }, until = {
                joined = screen<Layer.Joined> { it.inviteUrl?.raw?.contains("#k=") == true }
            })
        }

        whenever { tap(UiIntent.ShareInvite) }
        // The same invite as the QR code the screen shows, with the event's name before the fragment for link previews
        // (decision record `changes/seal-event-name`, D5): a QR code is scanned and carries none.
        then {
            event<WorldEvent.Shared> { shared ->
                val scanned = joined.value.inviteUrl!!.raw
                val name = shared.text.substringAfter("?n=", "").substringBefore('#')
                shared.text.substringBefore('?') + "#" + shared.text.substringAfter('#') == scanned &&
                    URLDecoder.decode(name, Charsets.UTF_8) == Defaults.EVENT_NAME
            }
        }
    }

    @Test
    @Verifies(
        spec = "invite-link",
        requirement = "The joined screen offers the invite until the event's photos are deleted",
    )
    fun a_share_no_app_presents_leaves_the_joined_screen_as_it_was() = behaviour {
        lateinit var joined: Seen<Layer.Joined>
        given {
            createdEvent()
            step("joined", act = { confirmJoin() }, until = {
                joined = screen<Layer.Joined> { it.inviteUrl != null }
                settled { true }
            })
            step("no app presents the share sheet", act = { systemUi.noSheet(true) }, until = {})
        }

        // The platform refuses the hand-off: nothing is shared, and the screen and the invite stay as they were.
        whenever { tap(UiIntent.ShareInvite) }
        then {
            never<WorldEvent.Shared>()
            neverScreen<Layer.Joined> { it.inviteUrl != joined.value.inviteUrl }
            settled { true }
        }
    }

    @Test
    @Verifies(
        spec = "app-experience",
        requirement = "The app menu leaves the app as it was",
        scenario = "Reading the Privacy Policy",
    )
    fun a_menu_link_opens_its_page_outside_the_app() = behaviour {
        whenever { tap(UiIntent.OpenLink(AppLink.PRIVACY_POLICY)) }
        then { event<WorldEvent.UrlOpened> { it.url == OwnPageText.url(OwnPage.PRIVACY_POLICY) } }
    }

    @Test
    @Verifies(spec = "photo-access", requirement = "Once the member has answered, the access line leads to Settings")
    fun opening_settings_opens_the_app_s_settings_page_once() = behaviour {
        whenever { tap(UiIntent.OpenSettings) }
        then { times(1) { event<WorldEvent.SettingsOpened>() } }
    }

    @Test
    fun choosing_more_photos_presents_the_platform_s_picker() = behaviour {
        given { photoAccess(PhotoGrant.LIMITED) }

        whenever { tap(UiIntent.ChoosePhotos) }
        then { times(1) { event<WorldEvent.LibraryPickerShown>() } }
    }

    @Test
    fun the_operating_system_ending_an_extension_invocation_is_recorded_as_an_ordinary_end() = behaviour {
        // The extension only records the end: what is observable is that it is no failure — none reaches the crash
        // reporter — and that the app settles behind it.
        whenever { extensionHost.terminate() }
        then {
            never<WorldEvent.EventReceived>()
            settled { true }
        }
    }
}
