package app.wakelark.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import app.wakelark.R

/**
 * The Help screen: the quick start text from activity_help.xml, and the list of phone commands with the
 * user's command switches applied. Opened from the drawer and from the quick start button in Settings.
 */
class HelpActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_help)
        AssistantNameUi.apply(findViewById(android.R.id.content))
        // The same list as Settings, Phone commands and "what can I say?", with the switches applied.
        findViewById<android.widget.TextView>(R.id.tv_help_commands)?.text =
            app.wakelark.commands.PhoneCommand.helpText(app.wakelark.settings.SettingsManager(this).getCommandsOff(), markdown = false)

        navDrawer.install(getString(R.string.nav_help))
    }

    private val navDrawer by lazy { NavDrawer(this, R.id.nav_help) }

}
