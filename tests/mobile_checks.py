import json
"""Cross-platform configuration and source invariants. Run from the repository root."""
from pathlib import Path
import plistlib
import unittest
from xml.etree import ElementTree as ET

app = Path("android/app/src/main")
android = app / "java/app/hermes/android"
ios = Path("ios/Hermes")


class MobileChecks(unittest.TestCase):
    def test_pulse_scope_and_delivery(self):
        for path in (ios / "App/Pulse.swift", android / "vm/Pulse.kt"):
            code = path.read_text()
            schedule = code.split("func pulseSchedule(" if path.suffix == ".swift" else "fun Machine.pulseSchedule(")[-1]
            self.assertIn("DeviceAuth.authenticate", schedule)
            self.assertIn("planEpoch", schedule)
            self.assertIn('"local"', schedule)
            self.assertIn('"bot-chat:" + name', code)
            self.assertIn("pulseDefault",code)
            self.assertIn("appliedDelivery",schedule)
            self.assertIn("effectiveLocal",code)
            self.assertIn("pulseDestination(p) == delivery",schedule)
            self.assertIn('result["deliver"]',schedule)
            self.assertIn("enabled_toolsets", schedule)
            self.assertIn("cron/output/", code)
            self.assertIn("## Response", code)
            self.assertIn("f.truncated" if path.suffix == ".kt" else "file.truncated",code)
            self.assertIn("api/fs/list",code)
            self.assertNotIn("installSkill",code)
            self.assertNotIn("prompt.submit",code)

    def test_pulse_lifecycle(self):
        for path in (ios / "App/Alerts.swift",android / "vm/Alerts.kt"):
            source = path.read_text()
            for hook in ("pulse.erase()", "pulse.reschedule(", "pulse.refresh("):
                self.assertIn(hook,source)
        for path in (ios / "App/Pulse.swift", android / "vm/Pulse.kt"):
            code = path.read_text()
            self.assertIn("digest(body)",code)
            self.assertIn("seen",code)
            self.assertIn("retired",code)
            self.assertIn("audible(",code)
        self.assertEqual(Path("ios/Hermes.xcodeproj/project.pbxproj").read_text().count("Pulse.swift in Sources"),2)

    def test_build19_navigation(self):
        for menu,chat,editor,home,settings in [
            (ios/"App/WorkspaceMenu.swift",ios/"Views/BotChatView.swift",ios/"App/Pulse.swift",
             ios/"Views/BotsHomeView.swift",ios/"Views/SettingsView.swift"),
            (android/"ui/WorkspaceMenu.kt",android/"ui/BotChatScreen.kt",android/"ui/PulseScreen.kt",
             android/"ui/BotsHome.kt",android/"ui/Settings.kt")]:
            for label in ("Settings","Add device","SPACES","Create a space","space.id","space.symbol","Needs attention"):
                self.assertIn(label,menu.read_text())
            for token in ('"Pulse"', "SuggestionRail","PulseShortcuts","PulseHome","Morning Pulse"):
                for f in (menu,chat,home):
                    self.assertNotIn(token,f.read_text())
            for token in ("Reading list","Latest","Change icon","Move to Library","Search this space","Save & start","local only"):
                self.assertIn(token,editor.read_text())
            for token in ("Daily briefing","07:30","pulseDefault"):
                self.assertIn(token,settings.read_text())
        self.assertEqual(Path("ios/Hermes.xcodeproj/project.pbxproj").read_text().count("WorkspaceMenu.swift in Sources"),2)

    def test_home_search_and_capabilities(self):
        for file in (ios/"Views/BotsHomeView.swift",android/"ui/BotsHome.kt"):
            src=file.read_text()
            for key in ("CapabilitiesButton","Search","pulseDefault","homeBots","cachedChats","isSignedIn","visible","openSpace" if file.suffix==".swift" else "showHub","Organize bots"):
                self.assertIn(key,src)
            self.assertNotIn("Good morning",src)
            self.assertNotIn("prompt.submit",src)

    def test_home_search_first_outside_tap(self):
        home=(ios/"Views/BotsHomeView.swift").read_text()
        root=(ios/"App/HermesApp.swift").read_text()
        self.assertIn("guard searching else { return nil }", home)
        self.assertIn("HomeSearchTarget(bounds: bounds, dismiss: { searching = false })", home)
        self.assertIn("OutsideSearchField(field: proxy[target.bounds]), eoFill: true", home)
        self.assertIn(".onTapGesture { target.dismiss() }", home)
        self.assertIn('.accessibilityLabel("Clear search")', home)
        self.assertIn(".dismissHomeSearchOnOutsideTap(enabled: hub == nil && !drawer", root)
        self.assertLess(root.index(".overlay(alignment:.leading)"),root.index(".dismissHomeSearchOnOutsideTap"))

    def test_shared_control_theme(self):
        theme=(ios/"App/Theme.swift").read_text()
        self.assertIn("accessibilityReduceTransparency",theme)
        self.assertIn(".thinMaterial",theme)
        for name in ("BotsHomeView","CapabilitiesView","Composer","GroupChatView"):
            self.assertIn(".floatingSurface(",(ios/"Views"/(name+".swift")).read_text())
        drawer=(ios/"App/WorkspaceMenu.swift").read_text()
        self.assertNotIn("Color.mint",drawer)
        self.assertIn(".isSelected",drawer)
        for name in ("VaultView","ProvidersView","SettingsView","BotEditorView","RoutinesView","ChatsView"):
            self.assertIn(".workspaceBar()",(ios/"Views"/(name+".swift")).read_text())
        for name in ("BotsHome","CapabilitiesScreen","WorkspaceMenu","Composer","GroupChatScreen","Common"):
            self.assertIn(".floatingSurface(",(android/"ui"/(name+".kt")).read_text())

    def test_compact_home_dock(self):
        home=(ios/"Views/BotsHomeView.swift").read_text()
        chats=(ios/"Views/ChatsView.swift").read_text()
        root=(ios/"App/HermesApp.swift").read_text()
        self.assertIn("HomeDock(query:$query, selected:.bots",home)
        self.assertIn("HomeDock(query:$query, selected:.chats",chats)
        self.assertNotIn(".searchable(",chats)
        for token in ('TextField(placeholder,text:$query)', 'tabButton(.bots', 'tabButton(.chats',
                      'CapabilitiesButton { searching = false; capabilities() }', '.accessibilityAddTraits'):
            self.assertIn(token,home)
        self.assertEqual(root.count("selectTab:selectHomeTab"),2)
        self.assertIn("case .tasks: choose(.tasks)",root)
        self.assertIn("tabButton(.tasks",home)
        self.assertIn("TasksView(menu:",root)
        home=(android/"ui/BotsHome.kt").read_text()
        chats=(android/"ui/ChatsScreen.kt").read_text()
        self.assertIn('HomeDock(query,{ query=it },Nav.Tab.BOTS',home)
        self.assertIn('HomeDock(query,{ query=it },Nav.Tab.CHATS',chats)
        for token in ("SearchBar(query,onChange,placeholder", "Nav.selectTab(Nav.Tab.BOTS)",
                      "Nav.selectTab(Nav.Tab.CHATS)", 'Nav.push("capabilities")', ".selectableGroup()", "role=Role.Tab"):
            self.assertIn(token,home)
        self.assertIn(".imePadding()",chats)
        self.assertIn("Modifier.weight(1f).fillMaxWidth()",chats)
        self.assertNotIn("SearchBar(",chats)

    def test_ios_microphone_exception_boundary(self):
        voice=(ios/"ViewModels/Voice.swift").read_text()
        guard=(ios/"ViewModels/MicrophoneGuard.m").read_text()
        self.assertIn("guard session.isInputAvailable, route.usable",voice)
        self.assertLess(voice.index("guard session.isInputAvailable"),voice.index("HMStartMicrophone(freshEngine, req)"))
        self.assertLess(voice.index("HMStartMicrophone(freshEngine, req)"),voice.index("engine = freshEngine"))
        self.assertNotIn(".installTap(",voice)
        self.assertIn("inputFormatForBus:0",guard)
        self.assertIn("outputFormatForBus:0",guard)
        self.assertIn("format.sampleRate > 0 && format.channelCount > 0",guard)
        self.assertLess(guard.index("!ValidFormat(hardware)"),guard.index("installTapOnBus:0"))
        self.assertIn("format:nil",guard)
        self.assertIn("@catch (NSException *exception)",guard)
        self.assertIn("Cleanup(engine, installed)",guard)
        self.assertIn("if (installed)",guard)
        project=Path("ios/Hermes.xcodeproj/project.pbxproj").read_text()
        self.assertEqual(project.count("MicrophoneGuard.m in Sources"),2)
        self.assertEqual(project.count("SWIFT_OBJC_BRIDGING_HEADER = Hermes/ViewModels/MicrophoneGuard.h"),2)
        self.assertEqual(project.count("GCC_ENABLE_OBJC_EXCEPTIONS = YES"),2)

    def test_pulse_initial_selection_compiler_workaround(self):
        code=(ios/"App/Pulse.swift").read_text()
        self.assertIn(".task { await loadPage() }",code)
        self.assertNotIn("p.items.first(where:{ $0.sid == sid && $0.ready }) ??",code)
        selector=code.split("func initialSpaceID(forSession sessionID: String?) -> String?",1)[1].split("var spaces",1)[0]
        self.assertIn("guard let sessionID else { return nil }",selector)
        self.assertLess(selector.index("item.sid == sessionID && item.ready"),selector.index("item.sid == sessionID && !item.done"))
        load=code.split("private func loadPage() async",1)[1].split("@ViewBuilder private var editorContent",1)[0]
        self.assertLess(load.index("spaceID = initialID"),load.index("spaceID = requestedID"))
        self.assertLess(load.index("guard exists else"),load.index("await store.recover"))
        self.assertLess(load.index("await store.recover"),load.index("await store.refresh"))

    def test_voice_lifecycle(self):
        voice=(ios/"ViewModels/Voice.swift").read_text()
        for token in ("guard !isListening && !isStarting", "guard attempt == listenGeneration",
                      "routeChangeNotification", "interruptionNotification", "mediaServicesWereResetNotification",
                      "AVAudioEngineConfigurationChange", "HMStopMicrophone(previous)",
                      "setActive(false, options: .notifyOthersOnDeactivation)",
                      "guard self.utterance === utterance", "guard route == InputRoute(session)"):
            self.assertIn(token,voice)
        cancel=voice.split("func cancelListening()",1)[1].split("private func failListening",1)[0]
        for token in ("listenGeneration += 1", "conversationMode = false", "isStarting = false",
                      "onFinished = nil", "teardownAudio()"):
            self.assertIn(token,cancel)
        self.assertNotIn("done?(",cancel)
        androidVoice=(android/"vm/Voice.kt").read_text()
        for token in ("if (isListening || isStarting)", "if (attempt != listenGeneration) return",
                      "r.startListening(intent)", "catch (e: Exception)", "failListening(",
                      "releaseRecognizer(cancel = true)", "id != currentUtterance", "TextToSpeech.SUCCESS"):
            self.assertIn(token,androidVoice)
        androidCancel=androidVoice.split("fun cancelListening()",1)[1].split("private fun releaseRecognizer",1)[0]
        for token in ("++listenGeneration", "conversationMode = false", "isStarting = false",
                      "onFinished = null", "releaseRecognizer(cancel = true)"):
            self.assertIn(token,androidCancel)
        self.assertNotIn("invoke",androidCancel)

    def test_compact_bot_rows(self):
        for file,loop,avatar,badge in [
            (ios/"Views/BotsHomeView.swift","ForEach(machine.homeBots)","BotAvatar(bot: bot, size: 52)",".topTrailing"),
            (android/"ui/BotsHome.kt","for (bot in machine.homeBots)","BotAvatar(bot, 52.dp)","Alignment.TopEnd")]:
            src=file.read_text()
            for token in (loop,avatar,badge,"isDefault || favorite","Default bot","machine.pulseDefault?.id == bot.id"):
                self.assertIn(token,src)
            self.assertNotIn("featured",src)
            self.assertNotIn("96.dp",src)
            self.assertNotIn("size:96",src)

    def test_generate_now(self):
        for ui,model,chat in [(ios/"App/Pulse.swift",ios/"App/Pulse.swift",ios/"ViewModels/BotChat.swift"),
                              (android/"ui/PulseScreen.kt",android/"vm/Pulse.kt",android/"vm/BotChat.kt")]:
            for key in ("This space is empty","Generate now","Add interests","No matches","isSideChat","generateSpace","store.recover"):
                self.assertIn(key,ui.read_text())
            self.assertNotIn("when Hermes returns a matching section",ui.read_text())
            for key in ("oneTimePrompt","pendingSession","generatedAfter","generatedFor","errorText","isStreaming"):
                self.assertIn(key,model.read_text())
            for key in ("saveSpaceReply","spaceRequest","response_reused","interrupted","cacheID","oneTimePrompt"):
                self.assertIn(key,chat.read_text())
            self.assertNotIn("pulseSchedule",chat.read_text())
            self.assertNotIn("api/cron/jobs",chat.read_text())

    def test_space_research(self):
        for ui,model,chat in [(ios/"App/Pulse.swift",ios/"App/Pulse.swift",ios/"ViewModels/BotChat.swift"),
                              (android/"ui/PulseScreen.kt",android/"vm/Pulse.kt",android/"vm/BotChat.kt")]:
            for token in ("Generate again","Open generation chat","MarkdownText","Generate now always requests public research"):
                self.assertIn(token,ui.read_text())
            self.assertIn("let web = true" if ui.suffix==".swift" else "target.generateSpace(space,true)",ui.read_text())
            prompt=model.read_text()
            for token in ("Actively search the public web","interest feed","first edition","Markdown source link","Do not access private accounts","If public web tools are unavailable","matchesGenerationPrompt"):
                self.assertIn(token,prompt)
            self.assertIn("request.session" if chat.suffix==".swift" else "req.session",chat.read_text())
            self.assertIn("Save & start",ui.read_text())

    def test_full_page_spaces(self):
        root=(ios/"App/HermesApp.swift").read_text()
        self.assertNotIn(".sheet(item:$hub)",root)
        self.assertIn("PulseHub(request:request)",root)
        self.assertIn("current:hub",root)
        reader=(ios/"App/Pulse.swift").read_text()
        self.assertIn("List { readerSection }",reader)
        self.assertIn("MenuToggle(action:navigation.menu)",reader)
        drawer=(ios/"App/WorkspaceMenu.swift").read_text()
        self.assertIn("current?.bot?.id == bot.id && current?.spaceID == space.id",drawer)
        androidRoot=(android/"ui/Root.kt").read_text()
        self.assertIn("HubContent(page.start,page.botID,page.spaceID,menu,page)",androidRoot)
        self.assertIn("Nav.spacePage?.active == (bot.id to space.id)",(android/"ui/WorkspaceMenu.kt").read_text())
        self.assertIn('menuAction=if (page=="Reader") spaceMenu',(android/"ui/PulseScreen.kt").read_text())
        self.assertIn("spacePage = null",(android/"ui/Nav.kt").read_text())

    def test_space_storage(self):
        for model in [ios/"App/Pulse.swift",android/"vm/Pulse.kt"]:
            code=model.read_text()
            for field in ("archived","saved","icon","visible","07:30","## followed by"):
                self.assertIn(field,code)
            summary=next(line for line in code.splitlines() if "summary" in line and "Interests" in line)
            for field in ("archived","saved","icon"):
                self.assertNotIn(field,summary)

    def test_spaces_parity(self):
        for path in (ios / "App/Pulse.swift", android / "ui/PulseScreen.kt"):
            code = path.read_text()
            for label in ("Current space" if path.suffix == ".swift" else "Create space", "More like this",
                          "Stop tracking","Unapplied changes","Allow public web research","Include in daily briefing",
                          "Mark complete","Listen to briefing","Correct details","Snooze one day"):
                self.assertIn(label,code)
            self.assertIn("chat.draft",code)
            self.assertNotIn("chat.send(",code)

    def test_plan_controls_are_authenticated_and_revalidated(self):
        for view in (ios / "Views/ArtifactViews.swift", android / "ui/ArtifactViews.kt"):
            edit = view.read_text().split("editPlan(", 1)[-1]
            auth = edit.index("DeviceAuth.authenticate")
            pinned = edit.index("pinnedPlans(", auth)
            read = edit.index("source.readText(path)", pinned)
            write = edit.index("source.writeText(path, next)", read)
            for check in ("epoch", "isConnected", "f.binary", "f.truncated", "f.path", "expected", "PlanParser.compatible"):
                self.assertIn(check, edit[read:write])
            self.assertNotIn("approval.respond", edit[:write])

    def test_plan_profile_checks(self):
        for machine in (ios / "ViewModels/Machine.swift", android / "vm/Machine.kt"):
            section = machine.read_text().split("pinnedPlans(", 1)[1].split("installedSkills(", 1)[0]
            for check in ("isConnected", "/plans/PINNED", "f.binary", "f.truncated", "PlanParser.pinned",
                          "describe(bot)", '"plan-mode"', '"enabled"', "== true"):
                self.assertIn(check, section)

    def test_plan_source_integration(self):
        project = Path("ios/Hermes.xcodeproj/project.pbxproj").read_text()
        for name in ("Plans.swift", "PlanViews.swift"):
            self.assertEqual(project.count(name + " in Sources"), 2)
        for model in (ios / "Models/Plans.swift", android / "model/Plans.kt"):
            source = model.read_text()
            self.assertNotIn("mazin", source.lower())
            for token in ("<!-- hermes-plan v1 -->", "subagent:", "needs-approval", "authenticated mobile app"):
                self.assertIn(token, source)

    def test_backup_exclusions(self):
        manifest = ET.parse(app / "AndroidManifest.xml").find("application")
        ns = "{http://schemas.android.com/apk/res/android}"
        self.assertEqual(manifest.get(ns + "allowBackup"), "false")
        self.assertEqual(manifest.get(ns + "dataExtractionRules"), "@xml/data_extraction_rules")
        config = ET.parse(app / "res/xml/data_extraction_rules.xml")
        for mode in ("cloud-backup", "device-transfer"):
            domains = {x.get("domain") for x in config.findall(mode + "/exclude") if x.get("path") == "."}
            self.assertTrue({"file", "sharedpref"} <= domains)

    def test_no_payload_diagnostics(self):
        for root, extension in [(ios, "*.swift"), (android, "*.kt")]:
            for path in root.rglob(extension):
                self.assertNotRegex(path.read_text(), r"Log\.(brief|rpc|chat)\(", str(path))

    def test_credential_storage(self):
        self.assertNotIn('getSharedPreferences("hermes.tokens.fallback"', (android / "core/ServerSettings.kt").read_text())
        self.assertIn("kSecAttrAccessibleWhenUnlockedThisDeviceOnly", (ios / "App/ServerSettings.swift").read_text())

    def test_release_settings(self):
        gradle = Path("android/app/build.gradle.kts").read_text()
        self.assertNotIn('signingConfigs.getByName("debug")', gradle)
        self.assertIn("isMinifyEnabled = true", gradle)
        info = plistlib.loads((ios / "Info.plist").read_bytes())
        self.assertEqual(info["CFBundleShortVersionString"], "$(MARKETING_VERSION)")

    def test_shared_browser_runtime(self):
        swift = (ios / "Views/BrowserAgent.swift").read_text()
        js = swift.split('static let core = #"""\n')[1].split('"""#')[0]
        self.assertEqual(js, (app / "assets/browser.js").read_text())
        self.assertIn("if (isSecret(f))", js)
        self.assertNotIn("addJavascriptInterface", (android / "ui/ChatBrowser.kt").read_text())

    def test_build_numbers(self):
        import re
        project = Path("ios/Hermes.xcodeproj/project.pbxproj").read_text()
        gradle = Path("android/app/build.gradle.kts").read_text()
        versions = set(re.findall(r"CURRENT_PROJECT_VERSION = (\d+);", project))
        self.assertEqual(versions, {re.search(r"versionCode = .*\?: (\d+)", gradle).group(1)})
        self.assertEqual(set(re.findall(r"MARKETING_VERSION = ([\d.]+);", project)),
                         {re.search(r'versionName = "([^"]+)"', gradle).group(1)})

    def test_sign_out_cache_boundary(self):
        for machine, chat, listing in [
            (ios / "ViewModels/Machine.swift", ios / "ViewModels/BotChat.swift", ios / "Views/ChatsView.swift"),
            (android / "vm/Machine.kt", android / "vm/BotChat.kt", android / "ui/ChatsScreen.kt"),
        ]:
            source = machine.read_text()
            logout = source.split(" signOut() {", 1)[1].split("\n    }", 1)[0]
            self.assertLess(logout.index("deleteCache()"), logout.index("cacheID ="))
            self.assertIn("fileCache.", logout)
            self.assertRegex(source, r"if .?isSignedIn.*restoreCache.*else.*deleteCache")
            self.assertRegex(source, r"ArtifactBook.forgetAll\((machineID: )?cacheID\)")
            self.assertIn("machine.cacheID", chat.read_text())
            self.assertRegex(listing.read_text(), r"machines.filter.*isSignedIn.*flatMap.*cachedChats")

    def test_lock_gate(self):
        swift = (ios / "App/HermesApp.swift").read_text()
        kotlin = (android / "MainActivity.kt").read_text()
        self.assertIn("if enabled && !unlocked", swift)
        self.assertIn("await DeviceAuth.authenticate", swift)
        self.assertRegex(swift, r"(?s)if next == .background.*unlocked = false")
        self.assertIn("if (AppLock.locked) UnlockScreen() else RootScreen()", kotlin)
        self.assertRegex(kotlin, r"(?s)override fun onStop\(\).*AppLock.background\(\)")
        self.assertIn("if (!DeviceAuth.authenticate", (android / "core/DeviceAuth.kt").read_text())

    def test_skill_scope(self):
        for path, selection, guard, call in [
            (ios / "Views/CapabilitiesView.swift", "selected.intersection(eligible)", "targets.contains(b.name)", "machine.installSkill("),
            (android / "ui/CapabilitiesScreen.kt", "selected.intersect(eligible)", "bot.name !in targets", "m.installSkill("),
        ]:
            source = path.read_text()
            self.assertIn(selection, source)
            self.assertIn("Already added", source)
            self.assertLess(source.index(guard), source.index(call))
            self.assertIn("installedByBot", source.split(guard)[1].split(call)[0])

    def test_session_only_models(self):
        for path in [ios / "ViewModels/BotChat.swift", android / "vm/BotChat.kt"]:
            method = path.read_text().split(" switchModel(", 1)[1].split("    private ", 1)[0]
            for token in ['"config.set"', '"session_id"', '"scope"', '--session', '"reset"', '"confirm_expensive_model"', '"confirm_required"']:
                self.assertIn(token, method)
            self.assertNotIn("configure(", method)
            self.assertNotIn("--global", method)

    def test_authority_prompt_fields(self):
        for f, legacy in [(ios/"ViewModels/Machine.swift", 'if !gateway.canonical'),
                          (android/"vm/Machine.kt", 'if (!gateway.canonical)')]:
            method=f.read_text().split("func respond(_ item:" if f.suffix==".swift" else "fun respond(item:",1)[1].split("companion object",1)[0]
            fields=method.split("var params:" if f.suffix==".swift" else "val params =",1)[1].split("gateway.request(",1)[0]
            import re
            keys=set(re.findall(r'"([a-z_]+)"',fields))
            self.assertEqual(keys,{"profile","session_id","prompt_id","execution_generation","choice","answer","request_id"})
            self.assertEqual(fields.count('"request_id"'),1)
            self.assertIn(legacy, next(line for line in fields.splitlines() if '"request_id"' in line))
            self.assertLess(method.index("sending"), method.index("DeviceAuth.authenticate"))
            self.assertLess(method.index("item.generation"),method.index("DeviceAuth.authenticate"))
            self.assertEqual(method.count("gateway.request("),1)
            self.assertIn("Delivery unconfirmed",method)
            self.assertIn("invalid_params",method)

    def test_shared_attention_queue(self):
        for root, ext in [(ios / "ViewModels", ".swift"), (android / "vm", ".kt")]:
            machine = (root / ("Machine" + ext)).read_text()
            chat = (root / ("BotChat" + ext)).read_text()
            router = (root / ("AppStore" + ext)).read_text()
            self.assertIn("machine.catchUp()", router)
            refresh = (ios / "App/Alerts.swift" if ext == ".swift" else android / "vm/Alerts.kt").read_text()
            self.assertIn("refreshApprovals()", refresh.split("catchUp()",1)[1])
            self.assertIn("m.track(req.method", router)
            self.assertIn("SecureRequest.methods", router)
            self.assertIn("attentionItem", chat)
            for token in ["approval.pending", "clarify.respond", "approval.respond", "item.deadline", "item.pid", "item.generation", "item.sid", "item.profile"]:
                self.assertIn(token, machine)
            self.assertNotIn("approval.respond", chat)

    def test_read_only_notification_probe(self):
        for path in [ios / "Views/SettingsView.swift", android / "vm/Machine.kt"]:
            probe = path.read_text().split("hermes-mobile-app-connector/pair", 1)[1][:500]
            self.assertIn("get", probe.lower())
            self.assertNotIn("post", probe.lower())
            self.assertNotIn("install_key", probe)

    def test_document_navigation_revokes_approval(self):
        agent = (ios / "Views/BrowserAgent.swift").read_text()
        self.assertIn("approvedRevision == model.pageRevision", agent)
        self.assertIn("didStartProvisionalNavigation", (ios / "Views/BrowserView.swift").read_text())
        browser = (android / "ui/ChatBrowser.kt").read_text()
        self.assertIn("state.stop()", browser.split("onPageStarted", 1)[1].split("onPageFinished", 1)[0])

    def test_notifications_and_link_routing(self):
        manifest = ET.parse(app / "AndroidManifest.xml")
        key = "{http://schemas.android.com/apk/res/android}"
        self.assertTrue(any(x.get(key+"name")=="android.permission.POST_NOTIFICATIONS" for x in manifest.findall("uses-permission")))
        service = next(x for x in manifest.findall("application/service") if x.get(key+"name").endswith(".PushService"))
        self.assertEqual(service.get(key+"exported"),"false")
        info = plistlib.loads((ios / "Info.plist").read_bytes())
        self.assertIn("remote-notification", info["UIBackgroundModes"])
        self.assertIn("Alerts.swift in Sources",Path("ios/Hermes.xcodeproj/project.pbxproj").read_text())
        for path in [ios / "App/Alerts.swift", android / "vm/Alerts.kt"]:
            source = path.read_text()
            for expected in ["canonicalResolvedID", "cachedChats", "resolveAlert", "binding", "thread", "refreshApprovals()", "refreshChats()"]:
                self.assertIn(expected,source)
            for forbidden in ["preview_key", "install_key", "approval.respond", "session.create"]:
                self.assertNotIn(forbidden,source)

    def test_signout_removes_alerts(self):
        for path in [ios / "ViewModels/Machine.swift", android / "vm/Machine.kt"]:
            logout = path.read_text().split(" signOut() {",1)[1].split("\n    }",1)[0]
            self.assertLess(logout.index("alerts.erase()"), logout.index("cacheID ="))

    def test_routine_management_is_authenticated(self):
        for path in (ios / "ViewModels/Machine.swift", android / "vm/Machine.kt"):
            code = path.read_text()
            self.assertIn("DeviceAuth.authenticate", code.split(("func " if path.suffix == ".swift" else "fun ") + "confirmRoutine(", 1)[1][:300])
            for verb in ("setRoutine(", "removeRoutine(", "addRoutine("):
                body = code.split(("func " if path.suffix == ".swift" else "fun ") + verb, 1)[1][:400]
                self.assertIn("confirmRoutine(", body.split("cron.manage", 1)[0])

    def test_http_consent_is_user_choice(self):
        for path in (ios / "ViewModels/Machine.swift", android / "vm/Machine.kt"):
            code = path.read_text()
            self.assertIn("if consented", code) if path.suffix == ".swift" else self.assertIn("if (consented)", code)
            self.assertNotRegex(code, r"\n\s*ServerSettings\.rememberConsent\(saved\)")
            self.assertIn("requireHTTPConsent(allowHTTP)", code)
        for path in (ios / "Views/SettingsView.swift", android / "ui/Settings.kt"):
            code = path.read_text()
            self.assertIn("allowHTTP", code.split("addMachine(", 1)[1][:250])
            self.assertIn("signIn(acceptHTTP)" if path.suffix == ".kt" else "signIn(allowHTTP: acceptHTTP)", code)

    def test_gateway_urls_are_checked_before_opening(self):
        for path in (android / "ui/ProvidersScreens.kt", android / "ui/CapabilitiesScreen.kt",
                     ios / "Views/ProvidersView.swift", ios / "Views/CapabilitiesView.swift"):
            code = path.read_text()
            self.assertNotIn("openURL(", code)
            self.assertNotIn("openUrl(", code)
            self.assertNotIn("ACTION_VIEW", code)
        self.assertNotIn("openURL", (ios / "Views/ProvidersView.swift").read_text().split("private func begin()", 1)[1][:600])
        self.assertNotIn("open(", (android / "ui/CapabilitiesScreen.kt").read_text().split("phase = \"waiting\"\n", 1)[1][:80])

    def test_artifact_links_need_confirmation(self):
        code = (android / "ui/ArtifactViews.kt").read_text()
        client = code.split("private class SandboxClient", 1)[1].split("\n}\n", 1)[0]
        self.assertNotIn("openUri", client)
        self.assertIn("ConfirmDialog(\"Open this page?\"", code)

    def test_previews_refuse_sensitive_paths(self):
        for path in (ios / "ViewModels/Machine.swift", android / "vm/Machine.kt"):
            code = path.read_text()
            for verb in ("readText(path", "fileData(path"):
                self.assertIn("isPreviewable(path)", code.split(("func " if path.suffix == ".swift" else "fun ") + verb, 1)[1][:300])
        for path in (ios / "Views/MediaViews.swift", android / "ui/MediaViews.kt"):
            self.assertIn("isPreviewable(p)", path.read_text())

    def test_payment_and_vault_are_capture_protected(self):
        self.assertIn("SecureWindow()", (android / "ui/SecureEntry.kt").read_text().split("fun PaymentConfirmCard(", 1)[1][:300])
        self.assertIn(".privacySensitive()", (ios / "Views/SecureEntry.swift").read_text().split("struct PaymentConfirmCard", 1)[1])
        vault = (ios / "Views/VaultView.swift").read_text()
        self.assertIn(".privacySensitive()", vault.split("struct VaultGate", 1)[1].split("private func unlock", 1)[0])
        self.assertGreaterEqual(vault.count(".privacySensitive()"), 4)

    def test_bot_editor_sends_only_changes(self):
        for path in (ios / "Views/BotEditorView.swift", android / "ui/BotEditor.kt"):
            code = path.read_text()
            self.assertNotIn('"soul": soul])', code)
            self.assertNotIn('"soul" to soul))', code)
            self.assertIn("loadedSoul", code)
            self.assertIn("Hermes asked before applying this change", code)

    def test_space_recovery_matches_android(self):
        code = (ios / "App/Pulse.swift").read_text()
        recover = code.split("func recover(", 1)[1].split("\n    }\n", 1)[0]
        self.assertIn("snapshotReady(snap)", recover)
        self.assertIn("fullTranscript(", recover)
        self.assertNotIn("limit:40),", recover)
        self.assertIn("trimmingCharacters", code.split("func matchesGenerationPrompt(", 1)[1][:300])
        self.assertIn("request.prompt.trimmingCharacters", (ios / "ViewModels/BotChat.swift").read_text())

    def test_attention_approvals_fetch_missing_generation(self):
        for path in (ios / "ViewModels/Machine.swift", android / "vm/Machine.kt"):
            code = path.read_text()
            body = code.split("func respond(" if path.suffix == ".swift" else "fun respond(", 1)[1][:1400]
            self.assertLess(body.index("currentGeneration(item)"), body.index("Reopen this chat to load the current request"))
            self.assertIn('"omit_messages"', code.split("currentGeneration(_ item" if path.suffix == ".swift" else "currentGeneration(item: AttentionItem)", 1)[1][:500])

    def test_file_cards_can_always_download(self):
        ios_card = (ios / "Views/MediaViews.swift").read_text().split("private struct FileCard", 1)[1].split("private var icon", 1)[0]
        self.assertIn('Button { Task { await open() } }', ios_card)
        kt = (android / "ui/MediaViews.kt").read_text()
        self.assertIn("openFile(path, source.data(path), share = true)", kt.split("Icons.Default.Download", 1)[1][:500])

    def test_markdown_and_html_cards_can_download_too(self):
        # A Markdown or HTML file opens in the app's own viewer. Its card and the viewer's bar both offer
        # the same download as any other file.
        ios_art = (ios / "Views/ArtifactViews.swift").read_text()
        self.assertEqual(ios_art.count('Image(systemName: "arrow.down.circle")'), 2)
        self.assertEqual(ios_art.count("ShareSheet(items: [url])"), 2)
        kt_art = (android / "ui/ArtifactViews.kt").read_text()
        self.assertEqual(kt_art.count("Icons.Default.Download"), 2)
        self.assertEqual(kt_art.count("share = true)"), 2)

    def test_model_picks_use_session_mutate_on_canonical_gateways(self):
        for path in (ios / "ViewModels/BotChat.swift", android / "vm/BotChat.kt"):
            code = path.read_text()
            body = code.split("func mutateModel(" if path.suffix == ".swift" else "fun mutateModel(", 1)[1][:2600]
            for token in ('"session.mutate"', '"expected_revision"', '"expected_generation"', '"request_id"', '"confirmation_required"'):
                self.assertIn(token, body)
            switch = code.split("func switchModel(" if path.suffix == ".swift" else "fun switchModel(", 1)[1]
            self.assertLess(switch.index("mutateModel("), switch.index('"config.set"'))

    def test_new_bots_get_machine_default_model(self):
        for path in (ios / "Views/BotsHomeView.swift", android / "ui/BotsHome.kt"):
            code = path.read_text()
            create = code.split('"profiles.create"', 1)[0][-900:]
            self.assertIn("modelCatalog()", create)
            self.assertIn('params["provider"]', create)

    def test_chat_header_floats_with_live_avatar(self):
        ios_chat = (ios / "Views/BotChatView.swift").read_text()
        self.assertIn(".chatBar()", ios_chat)
        self.assertNotIn(".workspaceBar()", ios_chat)
        self.assertIn("LiveBotAvatar(bot: currentBot", ios_chat)
        self.assertIn("accessibilityReduceMotion", (ios / "Views/BotsHomeView.swift").read_text())
        kt_chat = (android / "ui/BotChatScreen.kt").read_text()
        self.assertIn("ChatTopBar(", kt_chat)
        self.assertNotIn('TopBar("", onBack', kt_chat)
        self.assertIn("LiveBotAvatar(current", kt_chat)
        self.assertIn("ANIMATOR_DURATION_SCALE", (android / "ui/Common.kt").read_text())

    def test_new_bot_model_choice(self):
        self.assertIn('Picker("Model", selection: $modelChoice)', (ios / "Views/BotsHomeView.swift").read_text())
        self.assertIn('FormRow("Model", modelChoice?.second', (android / "ui/BotsHome.kt").read_text())

    def test_sent_images_show_as_a_chip_not_a_machine_path(self):
        # Hermes stores a sent image as "[Image attached at: <path>]" and "[screenshot]" lines in the user's
        # message. Both apps lift those into an attachment chip when a chat is loaded again.
        for path in (ios / "Models/Models.swift", android / "model/Models.kt"):
            body = path.read_text().split("splitFileRefs(")[-1][:2500]
            for marker in ('"[Image attached at: "', '"[Image attached: "', '"[screenshot]"', '"Image"'):
                self.assertIn(marker, body)

    def test_starter_ideas_in_tasks(self):
        for path in (ios / "Views/TasksView.swift", android / "ui/TasksScreen.kt"):
            code = path.read_text()
            for title in ("Create a Space", "Make a new Bot", "Create a web artifact", "Create a scheduled task", "Set up A2A messaging"):
                self.assertIn(title, code)
            self.assertIn("Nothing is sent until you send it", code)
            self.assertIn("hiddenStarterIdeas", code)
            self.assertIn("Who does it", code)
            self.assertIn("picksMachine", code)
            self.assertNotIn("prompt.submit", code)
        for path in (ios / "Views/BotChatView.swift", android / "ui/BotChatScreen.kt"):
            self.assertIn('"Thinking…"', path.read_text())

    def test_machine_level_suggestions(self):
        ios_view = (ios / "Views/TasksView.swift").read_text()
        android_view = (android / "ui/TasksScreen.kt").read_text()
        for code in (ios_view, android_view):
            for text in ("Suggestions are off", "Choose machines", "All machines", "Show in this list" if code is ios_view else "Machines shown",
                         "stays off until you turn it on", "Each machine stays off until you turn it on.",
                         "adds one routine to that bot", "A different file already there is never overwritten.",
                         "Stops publishing first, then pauses that routine.",
                         "A run already in progress finishes and uses the model, but can't publish.",
                         "Off. Its routine is paused.", "Off, but its routine is still scheduled.",
                         "Routines you made yourself, other machines and your connected apps.",
                         "Pause suggestion routine", "Schedule suggestion routine",
                         "older copy that ignores this switch", "so they stay hidden. Pull to retry.",
                         "No suggestions from the machines shown.", "This phone only shows them.", "Review in chat"):
                self.assertIn(text, code)
            # Nothing here may claim app access or on-device generation that isn't built, and the
            # choice is no longer kept on the phone.
            for text in ("Gmail", "Calendar", "FoundationModels", "on-device", "suggestionMachines"):
                self.assertNotIn(text, code)
        # Each machine is asked first, and only machines that say on are read.
        self.assertIn("await setup.loadAll(signedIn)\n        for m in configured {", ios_view)
        self.assertNotIn("for m in store.machines where m.isSignedIn {", ios_view)
        self.assertIn("it.isSignedIn && SuggestionSetup.status[it.id] == SuggestionSetup.Status.ON", android_view)
        # The list and its machines filter never change a machine's switch; only the setup screen does.
        ios_list = ios_view.split("struct TasksView: View")[1].split("private struct SuggestionMachinesSheet")[0]
        android_list = android_view.split("fun TasksScreen(")[1].split("data class StarterIdea(")[0]
        for code, call in ((ios_list, "setup.set("), (android_list, "SuggestionSetup.set(")):
            self.assertNotIn(call, code)
            self.assertNotIn("writeText", code.replace("entry.machine.writeText", ""))
        # The only routine work is on the managed routine: one add, one resume, one pause, each on an id
        # that came from SuggestionRoutine.steps. Nothing is removed and the list itself touches no routine.
        for code in (ios_view, android_view):
            for call in ("cron.manage", "removeRoutine"):
                self.assertNotIn(call, code)
            # The scheduled routine and a one-off check now: the only two adds. Changing how often it runs,
            # or updating its instructions, makes the managed routine again through replaceRoutine.
            self.assertEqual(code.count("addRoutine("), 2)
            self.assertEqual(code.count("replaceRoutine(found, "), 2)
            self.assertEqual(code.count("replaceRoutine("), 2)
            for text in ("Check now", "How often", "Kinds to include", "Bots to include", "Where it was seen", "Update this machine", "How this works",
                         "but that is an instruction, not a guarantee"):
                self.assertIn(text, code)
            self.assertEqual(code.count("setRoutine(found, "), 2)
            self.assertEqual(code.count("setRoutine("), 2)
            self.assertIn("SuggestionRoutine.steps(", code)
        for code in (ios_list, android_list):
            for call in ("setRoutine", "addRoutine", "routines("):
                self.assertNotIn(call, code)
        # A save only counts once the machine confirms it, and a failed first run says what to do.
        for code in ((ios / "Models/ProactiveTask.swift").read_text(), (android / "model/ProactiveTask.kt").read_text()):
            for text in ("saveProblem", "neither place the publisher reads the switch from could be written", "didn't keep the change", "Couldn't confirm the change"):
                self.assertIn(text, code)
        self.assertIn("SuggestionSetting.saveProblem(wanted: value, saved: saved, machineSays: answer", ios_view)
        self.assertIn("SuggestionSetting.saveProblem(value, saved, answer(m.id), m.label)", android_view)
        # Both calls (the switch and "finish this step") are on the setup screen.
        self.assertEqual(ios_view.count("setup.set("), 2)
        self.assertEqual(android_view.count("SuggestionSetup.set("), 2)
        # The section is labelled for what it holds.
        self.assertIn('.navigationTitle("Suggestions")', ios_view)
        self.assertIn('title:"Suggestions"', (ios / "Views/BotsHomeView.swift").read_text())
        self.assertIn('row("Suggestions"', (ios / "App/WorkspaceMenu.swift").read_text())
        self.assertIn('TopBar("Suggestions"', android_view)
        self.assertIn('HomeTabButton("Suggestions"', (android / "ui/BotsHome.kt").read_text())
        self.assertIn('Text("Suggestions")', (android / "ui/WorkspaceMenu.kt").read_text())

    def test_managed_suggestion_routine_matches_the_publisher(self):
        import re
        swift = (ios / "Models/ProactiveTask.swift").read_text()
        kotlin = (android / "model/ProactiveTask.kt").read_text()
        publisher = Path("scripts/proactive_tasks.py").read_text()
        # Same name, marker and schedule on both platforms; the schedule is the New routine form's default.
        def const(code, key):
            return re.search(r'(?:static let|const val) %s = "([^"]+)"' % key, code, re.I).group(1)
        for key in ("name", "marker", "schedule"):
            self.assertEqual(const(swift, key), const(kotlin, key), key)
        # The schedule is one Hermes takes: a cron line or "every 4h". "every day at 8am" is refused by its parser.
        self.assertEqual(const(swift, "schedule"), "0 8 * * *")
        for code in (swift, kotlin):
            for sent in ('"0 8 * * *"', '"0 8 * * 1-5"', '"0 8,16 * * *"', '"every 4h"', '"every 1h"', '"every 240m"', '"every 60m"'):
                self.assertIn(sent, code)
        self.assertEqual(const(swift, "nowName"), const(kotlin, "NOW_NAME"))
        self.assertEqual((const(swift, "nowSchedule"), const(kotlin, "NOW_SCHEDULE")), ("1m", "1m"))
        self.assertTrue(const(swift, "marker").startswith(const(swift, "markerPrefix")))
        self.assertEqual(const(swift, "markerPrefix"), const(kotlin, "MARKER_PREFIX"))
        # Same instructions on both platforms, and the commands come from the quoting functions, not from
        # text pasted into the prompt.
        def lines(code):
            body = code.split("func prompt(" if code is swift else "fun prompt(")[1].split("joined(" if code is swift else "joinToString(")[0]
            return re.findall(r'^\s+"((?:Step|If it does|Do not send).*)",$', body, re.M), body
        swift_lines, swift_body = lines(swift)
        kotlin_lines, kotlin_body = lines(kotlin)
        self.assertEqual(len(swift_lines), 6)
        self.assertEqual(swift_lines, kotlin_lines)
        for body, calls in ((swift_body, ("statusCommand(publisher: publisher, home: home)", "publishCommand(publisher: publisher, home: home, profile: profile)", "finishCommand(publisher: publisher, home: home)")),
                            (kotlin_body, ("statusCommand(publisher, home)", "publishCommand(publisher, home, profile)", "finishCommand(publisher, home)"))):
            for call in calls:
                self.assertIn(call, body)
            self.assertNotIn("python3", body)
        self.assertIn("replacing each <...> with one single-quoted shell argument", swift_body)
        # Every path and name goes through the quoting functions.
        for code in (swift, kotlin):
            self.assertIn('"python3 " + shellPath(publisher) + " --home=" + shellPath(home)', code)
            self.assertIn('--source=" + shellQuote(profile)', code)
            self.assertIn("isSafeForCommand(home)", code)
        vectors = json.loads(Path("tests/suggestion_command_vectors.json").read_text())
        for name in ("tests/mobile.swift", "android/app/src/test/java/app/hermes/android/model/ProactiveTaskTest.kt"):
            for shared in ("suggestion_command_vectors.json", "suggestion_setting_vectors.json", "fixtures/proactive_tasks_legacy.py"):
                self.assertIn(shared, Path(name).read_text())
        # Every flag the routine is told to use is one the publisher accepts.
        flags = set(re.findall(r"(?<=\s)--[a-z-]+", vectors[0]["status"] + " " + vectors[0]["publish"] + " " + vectors[0]["finish"]))
        self.assertEqual(flags, {"--home", "--status", "--finish", "--id", "--source", "--kind", "--title", "--reason", "--context", "--priority", "--ttl-hours", "--evidence"})
        for flag in flags:
            self.assertIn('"%s"' % flag, publisher)
        # The UI and docs don't present the routine's first step as a gate in front of the model.
        for path in (ios / "Views/TasksView.swift", android / "ui/TasksScreen.kt", Path("TASKS.md")):
            text = path.read_text()
            self.assertIn("is an instruction to the bot and not a guarantee", text)
            self.assertIn("A run already in progress finishes and uses the model, but can't publish.", text)

    def test_apps_provision_the_publisher_without_overwriting_unknown_files(self):
        import base64, re
        swift = (ios / "Models/ProactiveTask.swift").read_text()
        kotlin = (android / "model/ProactiveTask.kt").read_text()
        publisher = Path("scripts/proactive_tasks.py").read_text()
        # What each app carries is the repo's publisher, byte for byte. Change the script and this fails
        # until both copies are regenerated.
        for code in (swift, kotlin):
            carried = re.search(r'(?:static let base64|const val BASE64) = "([A-Za-z0-9+/=]+)"', code).group(1)
            self.assertEqual(base64.b64decode(carried).decode(), publisher)
            for mark in ('"def is_enabled("', '"class SuggestionsOff"', '"proactive-tasks-settings.json"'):
                self.assertIn(mark, code)
        for mark in ("def is_enabled(", "class SuggestionsOff", "proactive-tasks-settings.json"):
            self.assertIn(mark, publisher)
            self.assertNotIn(mark, Path("tests/fixtures/proactive_tasks_legacy.py").read_text())
        # Both look in the same two places, in the same order.
        self.assertIn('[home + "/tools/" + fileName, home + "/" + fileName]', swift)
        self.assertIn('listOf("$home/tools/$FILE_NAME", "$home/$FILE_NAME")', kotlin)
        # The screens write the publisher only as an install step, only the carried copy, and only keep a
        # place whose read-back matches. They never delete or rename anything on the machine.
        ios_view = (ios / "Views/TasksView.swift").read_text()
        android_view = (android / "ui/TasksScreen.kt").read_text()
        self.assertEqual(ios_view.count("SuggestionPublisher.script"), 1)
        self.assertEqual(android_view.count("SuggestionPublisher.script"), 1)
        self.assertIn("guard await write(m, path, SuggestionPublisher.script, owner) else { continue }\n                    if SuggestionPublisher.isInstalled(await read(m, path, owner)) { publisher = path }", ios_view)
        self.assertIn("if (write(m, path, SuggestionPublisher.script, owner) && SuggestionPublisher.isInstalled(read(m, path, owner))) publisher = path", android_view)
        for view in (ios_view, android_view):
            self.assertIn("SuggestionPublisher.installFailed(", view)
            self.assertIn("SuggestionPublisher.plan(", view)
        # Turning off never reads, installs or needs the publisher.
        self.assertIn("if on {\n            var found: [(path: String, file: MachineFile)] = []", ios_view)
        self.assertIn("if (on) plan = SuggestionPublisher.plan(", android_view)

    def test_apps_write_the_switch_the_publisher_reads(self):
        import sys, tempfile
        sys.path.insert(0, str(Path("scripts").resolve()))
        from proactive_tasks import SuggestionsOff, is_enabled, publish
        swift = (ios / "Models/ProactiveTask.swift").read_text()
        kotlin = (android / "model/ProactiveTask.kt").read_text()
        publisher = Path("scripts/proactive_tasks.py").read_text()
        # Same two files, in the same places, on both apps and in the publisher.
        self.assertIn('static let file = "settings.json"', swift)
        self.assertIn('const val FILE = "settings.json"', kotlin)
        self.assertIn('(home + "/proactive-tasks/" + file, home + "/proactive-tasks-settings.json")', swift)
        self.assertIn('Pair("$home/proactive-tasks/$FILE", "$home/proactive-tasks-settings.json")', kotlin)
        self.assertIn('(root / "proactive-tasks" / "settings.json", root / "proactive-tasks-settings.json")', publisher)
        # The screens read both places every time and save through the one shared rule.
        ios_view = (ios / "Views/TasksView.swift").read_text()
        android_view = (android / "ui/TasksScreen.kt").read_text()
        self.assertIn("SuggestionSetting.effective(canonical: canonical, fallback: fallback)", ios_view)
        self.assertIn("SuggestionSetting.effective(usual, second)", android_view)
        # What a machine leaves out is read from the same two files and written back with the switch.
        self.assertIn("SuggestionOptions.effective(canonical: canonical, fallback: fallback)", ios_view)
        self.assertIn("SuggestionOptions.effective(usual, second)", android_view)
        self.assertIn("(options[m.id.uuidString] ?? SuggestionOptions()).json(enabled: value)", ios_view)
        self.assertIn("(options[m.id] ?: SuggestionOptions()).json(value)", android_view)
        for name in ("exclude_kinds", "exclude_sources", "last-run.json"):
            for code in (swift, kotlin, publisher):
                self.assertIn(name, code)
        for view in (ios_view, android_view):
            self.assertEqual(view.count("SuggestionSetting.alsoWriteSecond("), 1)
            self.assertEqual(view.count("SuggestionSetting.saveProblem("), 1)
            self.assertIn("SuggestionSetting.staleCopy(", view)
        self.assertIn('"{\\"version\\":1,\\"enabled\\":\\(enabled)}"', swift)
        self.assertIn('"{\\"version\\":1,\\"enabled\\":$enabled}"', kotlin)
        render = lambda on: '{"version":1,"enabled":%s}' % ("true" if on else "false")
        task = dict(id="a", title="Review", reason="Due", context="Draft", source="default", kind="custom", priority=50, ttl_hours=2)
        for place in ("proactive-tasks/settings.json", "proactive-tasks-settings.json"):
            with tempfile.TemporaryDirectory() as home:
                target = Path(home) / place
                target.parent.mkdir(exist_ok=True)
                target.write_text(render(False))
                self.assertFalse(is_enabled(home))
                with self.assertRaises(SuggestionsOff):
                    publish(home, dict(task), 100)
                target.write_text(render(True))
                self.assertTrue(is_enabled(home))
                self.assertEqual(len(publish(home, dict(task), 100)), 1)
        # The feed mark the apps look for is the one the publisher writes.
        self.assertIn('{"version": 1, "gate": GATE, "tasks": rows[:LIMIT]}', publisher)
        for code in (swift, kotlin):
            self.assertIn("feedHonoursSwitch", code)

    def test_ios_sources_in_target(self):
        project = Path("ios/Hermes.xcodeproj/project.pbxproj").read_text()
        for name in ("BrowserAgent", "BrowserView", "Artifacts", "ArtifactViews"):
            self.assertIn(name + ".swift in Sources", project)


if __name__ == "__main__":
    unittest.main()
