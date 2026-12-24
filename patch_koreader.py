#!/usr/bin/env python3
"""Puts the launcher inside a KOReader source tree. Safe to run again: files are restored first.

usage: patch_koreader.py KOREADER_DIR
"""
import pathlib, shutil, subprocess, sys

here = pathlib.Path(__file__).resolve().parent
ko = pathlib.Path(sys.argv[1]).resolve()
droid = ko / "platform/android/luajit-launcher"
java = "app/src/main/java/org/koreader/launcher/"


def restore(repo, *files):
    subprocess.run(["git", "-C", repo, "checkout", "--", *files], check=True)


def edit(path, *swaps):
    text = path.read_text()
    for old, new in swaps:
        if text.count(old) != 1:
            sys.exit(f"{path}: expected this once, found {text.count(old)} times:\n{old}")
        text = text.replace(old, new)
    path.write_text(text)


restore(ko, "make/android.mk", "reader.lua", "platform/android/llapp_main.lua", "frontend/apps/reader/readerui.lua",
        "frontend/apps/reader/modules/readermenu.lua", "frontend/apps/reader/modules/readerstatus.lua",
        "frontend/apps/reader/modules/readerback.lua", "frontend/apps/reader/modules/readerview.lua",
        "frontend/apps/filemanager/filemanager.lua")
restore(droid, "app/build.gradle", "build.gradle", "assets/android.lua", java + "MainActivity.kt", java + "MainApp.kt",
        java + "LuaInterface.kt", "app/src/fdroid", "app/src/main/res/drawable/splash_icon.xml")

# Launcher source goes in KOReader's "fdroid" flavor, the one without its own updater.
flavor = droid / "app/src/fdroid"
for d in flavor.iterdir():
    shutil.rmtree(d) if d.is_dir() else d.unlink()
for name in ("java", "res", "assets", "AndroidManifest.xml"):
    src = here / "app" / name
    shutil.copytree(src, flavor / name) if src.is_dir() else shutil.copy(src, flavor / name)
plugin = ko / "plugins/bookorbit.koplugin"
if plugin.exists():
    shutil.rmtree(plugin)
shutil.copytree(here / "koreader-plugin/bookorbit.koplugin", plugin)

# KOReader unpacks its files when version.txt changes. A checksum makes that happen for every changed
# launcher, not only for a new KOReader version.
edit(ko / "make/android.mk", ("-PprojectName='KOReader'", "-PprojectName='Inklination'"),
     ("\t$(ANDROID_LAUNCHER_DIR)/gradlew \\\n", "\techo \"$(VERSION)_$(DIST)_$$(cksum <$(ANDROID_ASSETS)/module/koreader.7z | cut -d' ' -f1)\""
      " >$(ANDROID_ASSETS)/module/version.txt\n\t$(ANDROID_LAUNCHER_DIR)/gradlew \\\n"))
# Android 11 is the oldest supported. Android warns about apps made for much older versions than its own, so
# the app is built for Android 14.
edit(droid / "build.gradle", ("ext.minSdk = 18", "ext.minSdk = 30"), ("ext.targetSdk = 30", "ext.targetSdk = 34"),
     ("ext.compileSdk = 30", "ext.compileSdk = 34"))
edit(droid / "app/build.gradle",
     ('applicationId "org.koreader.launcher"', 'applicationId "org.inklination.launcher"'),
     ("            applicationIdSuffix = '.fdroid'\n", ""),
     ("        release {\n", "        release {\n            signingConfig signingConfigs.debug\n"))

# KOReader and the launcher share one folder that belongs to the app.
edit(droid / java / "MainApp.kt",
     ("storage_path = Environment.getExternalStorageDirectory().absolutePath",
      'storage_path = (getExternalFilesDir(null) ?: getDir("bo_shared", MODE_PRIVATE)).absolutePath'),
     ("storage_path, File.separator, NAME.lowercase())", 'storage_path, File.separator, "koreader")'),
     ("import android.os.Environment\n", ""))
edit(droid / java / "MainActivity.kt",
     ("""        return if (MainApp.isAtLeastApi(Build.VERSION_CODES.R)) {
            Environment.isExternalStorageManager()
        } else {
            (ContextCompat.checkSelfPermission(this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED)
        }
""", "        return true\n"),
     # Apps built for Android 14 have to say whether other apps may send these.
     ("        registerReceiver(event, event.filter)", """        if (Build.VERSION.SDK_INT >= 33) registerReceiver(event, event.filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(event, event.filter)"""),
     ("        timeout.onResume(this)\n", "        timeout.onResume(this)\n        keepAwake()\n"),
     ("    override fun isDebuggable(): Boolean {", """    private var awake = false

    /** The launcher's "Keep screen on" setting. KOReader's own one is left alone. */
    private fun keepAwake() {
        val wanted = try { java.io.File(getExternalFilesDir(null), "koreader/inklination_screen.txt").readText().trim().endsWith(" 1") }
            catch (e: java.io.IOException) { false }
        if (wanted == awake) return
        awake = wanted
        val flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (wanted) window.addFlags(flag) else window.clearFlags(flag)
    }

    /** The book was closed: show the home screen and leave KOReader behind it to finish syncing. */
    override fun showLauncher() {
        startActivity(Intent(this, org.inklination.launcher.LauncherActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }

    override fun isDebuggable(): Boolean {"""))
edit(droid / java / "LuaInterface.kt", ("    fun isDebuggable(): Boolean\n", "    fun isDebuggable(): Boolean\n    fun showLauncher()\n"))
edit(droid / "assets/android.lua", ("    android.isDebuggable = function()\n", """    android.showLauncher = function()
        JNI:context(android.app.activity.vm, function(jni)
            jni:callVoidMethod(android.app.activity.clazz, "showLauncher", "()V")
        end)
    end

    android.isDebuggable = function()
"""))

# The launcher's orientation setting comes before a book's own.
(ko / "frontend/inklination.lua").write_text("""local Inklination = {}

--- The rotation the launcher is locked to, or nil when it follows the tablet.
function Inklination.rotation()
    local f = io.open(require("datastorage"):getDataDir() .. "/inklination_screen.txt")
    if not f then return end
    local mode = tonumber(f:read("*l"):match("^%-?%d+"))
    f:close()
    if mode and mode >= 0 then return mode end
end

return Inklination
""")
edit(ko / "frontend/apps/reader/modules/readerview.lua",
     ("""    if G_reader_settings:nilOrFalse("lock_rotation") then
        local setting_name""", """    local launcher_rotation = require("inklination").rotation()
    if launcher_rotation then
        self:onSetRotationMode(launcher_rotation)
    elseif G_reader_settings:nilOrFalse("lock_rotation") then
        local setting_name"""),
     ("""    if G_reader_settings:nilOrFalse("lock_rotation") then
        self.document.configurable.rotation_mode""", """    if G_reader_settings:nilOrFalse("lock_rotation") and not require("inklination").rotation() then
        self.document.configurable.rotation_mode"""))
edit(ko / "frontend/apps/filemanager/filemanager.lua",
     ("""        local mode = G_reader_settings:readSetting("fm_rotation_mode")""", """        local mode = require("inklination").rotation() or G_reader_settings:readSetting("fm_rotation_mode")"""))

leave = "{0}showFileManager(file)\n{1}require(\"android\").showLauncher()\n"
edit(ko / "frontend/apps/reader/readerui.lua", ("    self:onClose()\n    self:showFileManager(file)\n    return true",
     "    self:onClose()\n" + leave.format("    self:", "    ") + "    return true"))
edit(ko / "frontend/apps/reader/modules/readermenu.lua", ("                self.ui:onClose()\n                self.ui:showFileManager(file)\n",
     "                self.ui:onClose()\n" + leave.format("                self.ui:", "                ")))
edit(ko / "frontend/apps/reader/modules/readerstatus.lua", ("    self.ui:onClose()\n    self.ui:showFileManager(file)\n",
     "    self.ui:onClose()\n" + leave.format("    self.ui:", "    ")))
# Back returns from a followed link, and otherwise closes the book, without asking to exit KOReader.
edit(ko / "frontend/apps/reader/modules/readerback.lua",
     ("""        elseif self.ui.link:onGoBackLink(true) then -- show_notification_if_empty=true
            return true -- some location restored
        else
            -- ReaderLink has shown its notification that location stack is empty.
            -- On next "Back" only, proceed with the default behaviour
            self.back_resist = true
            return true
        end
""", """        elseif self.ui.link:onGoBackLink() then
            return true -- some location restored
        end
"""),
     ("""    if back_to_exit == "always" then
        self.ui:handleEvent(Event:new("Close"))
    elseif back_to_exit == "disable" then
        return true
    elseif back_to_exit == "prompt" then
        UIManager:show(ConfirmBox:new{
            text = _("Exit KOReader?"),
            ok_text = _("Exit"),
            ok_callback = function()
                self.ui:handleEvent(Event:new("Close"))
            end
        })
    end
""", """    if back_to_exit ~= "disable" then
        self.ui:handleEvent(Event:new("Home"))
    end
"""),
     ('local ConfirmBox = require("ui/widget/confirmbox")\n', ""))
# The color choice is made without a message over the first book.
edit(ko / "reader.lua", ("""    local InfoMessage = require("ui/widget/infomessage")
    UIManager:show(InfoMessage:new{
        text = _("Documents will be rendered in color on this device.\\nIf your device is grayscale, you can disable color rendering in the screen sub-menu for reduced memory usage."),
    })
""", ""))

# The plugin signs in with the file the launcher writes, and signs out when the launcher removes it.
edit(plugin / "main.lua",
     ("""    if not self.path then return end
    local provision_path = self.path .. "/" .. PROVISION_FILE
    local chunk = loadfile(provision_path)
    if not chunk then return end
""", """    local provision_path = require("datastorage"):getDataDir() .. "/" .. PROVISION_FILE
    local chunk = loadfile(provision_path)
    if not chunk then
        if self.settings.provision_fingerprint then
            self.settings.username = nil
            self.settings.userkey = nil
            self.settings.provision_fingerprint = nil
            G_reader_settings:flush()
        end
        return
    end
"""),
     ("        self.settings.provision_fingerprint = fingerprint\n        self.provision_applied = true\n",
      "        self.settings.provision_fingerprint = fingerprint\n        self.settings.auto_sync = true\n        self.provision_applied = true\n"),
     ("    os.remove(provision_path)\nend\n", "end\n"),
     ("    if not NetworkMgr:isConnected() then return end\n    if self.automatic_update_check_scheduled",
      "    -- Updates arrive with the launcher.\n    if not interactive then return end\n    if self.automatic_update_check_scheduled"))
print("KOReader tree is ready")
