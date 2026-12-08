package com.winlator.cmod.steam.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import com.winlator.cmod.steam.ImmersiveSteamActivity
import com.winlator.cmod.steam.SteamActivity
import com.winlator.cmod.steam.SteamSocial
import com.winlator.cmod.ui.theme.WinZTheme

/** A chat host, including notification deep links. Never opens a second Steam session. */
class SteamFriendsActivity : ImmersiveSteamActivity() {
    private val friendId = mutableLongStateOf(0)
    private val addFriend = mutableStateOf(false)
    private val requestSerial = mutableIntStateOf(0)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        readIntent(intent)
        setContent {
            WinZTheme(forceDark = true) {
                SteamFriendsScreen(onBack = { finish() }, initialFriendId = friendId.longValue, showAddFriend = addFriend.value, requestSerial = requestSerial.intValue)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIntent(intent)
    }

    private fun readIntent(intent: Intent) {
        friendId.longValue = runCatching { intent.getLongExtra(EXTRA_FRIEND_ID, 0) }.getOrDefault(0).coerceAtLeast(0)
        addFriend.value = runCatching { intent.getBooleanExtra(EXTRA_ADD_FRIEND, false) }.getOrDefault(false)
        requestSerial.intValue++
    }

    companion object {
        const val EXTRA_FRIEND_ID = "steam_friend_id"
        const val EXTRA_ADD_FRIEND = "steam_add_friend"

        /** Opens the library entry only; it does not join the friend's multiplayer session. */
        fun gameIntent(context: Context, friend: SteamSocial.Friend): Intent =
            Intent(context, SteamActivity::class.java).putExtra("steam_app_id", friend.app)
    }
}
