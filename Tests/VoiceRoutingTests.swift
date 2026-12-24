import Foundation

enum VoiceRoutingTests {
    private static let terminal = VoiceRouteApp(name: "Terminal", bundleIdentifier: "com.apple.Terminal")
    private static let whatsapp = VoiceRouteApp(name: "WhatsApp", bundleIdentifier: "net.whatsapp.WhatsApp")
    private static let slack = VoiceRouteApp(name: "Slack", bundleIdentifier: "com.tinyspeck.slackmacgap")
    private static let vscode = VoiceRouteApp(name: "Visual Studio Code", bundleIdentifier: "com.microsoft.VSCode")
    private static let chrome = VoiceRouteApp(name: "Google Chrome", bundleIdentifier: "com.google.Chrome")
    private static let running = [terminal, whatsapp, slack, vscode, chrome]

    private static func expectRoute(_ said: String, _ destination: VoiceRouteDestination, _ text: String,
                                    file: StaticString = #filePath, line: UInt = #line) {
        TestSupport.expectEqual(VoiceRouting.route(said, runningApps: running),
                                VoiceRoute(destination: destination, text: text), file: file, line: line)
    }

    private static func expectNoRoute(_ said: String, file: StaticString = #filePath, line: UInt = #line) {
        TestSupport.expectEqual(VoiceRouting.route(said, runningApps: running), nil, file: file, line: line)
    }

    static func run() {
        // Leading command with a delimiter, as Whisper usually punctuates it.
        expectRoute("Okay, type in terminal, git status", .app(terminal), "git status")
        expectRoute("Type in Terminal: npm run dev", .app(terminal), "npm run dev")
        expectRoute("Type this in WhatsApp. Running ten minutes late, sorry!", .app(whatsapp), "Running ten minutes late, sorry!")

        // Leading command without a delimiter: longest matching app name wins.
        expectRoute("type in visual studio code fix the login bug", .app(vscode), "fix the login bug")
        expectRoute("write in slack standup is moved to eleven", .app(slack), "standup is moved to eleven")

        // Wrapped and trailing forms.
        expectRoute("Type hello world in terminal.", .app(terminal), "hello world")
        expectRoute("Search best biryani near me on Google", .googleSearch, "best biryani near me")
        expectRoute("Type this thing in Google: cheap flights to Goa", .googleSearch, "cheap flights to Goa")
        expectRoute("Can we push the call to Friday, send it on WhatsApp.", .app(whatsapp), "Can we push the call to Friday")
        expectRoute("Running late, sorry! Send it to Slack.", .app(slack), "Running late, sorry!")
        expectRoute("Lunch at one? Send this to WhatsApp.", .app(whatsapp), "Lunch at one?")
        expectRoute("npm run dev then type it in terminal", .app(terminal), "npm run dev")

        // Aliases resolve to a running app.
        expectRoute("type in the browser: notype.so", .app(chrome), "notype.so")
        expectRoute("type in vs code, refactor this", .app(vscode), "refactor this")

        // Ordinary dictation must never be routed.
        expectNoRoute("Let's discuss this in Slack tomorrow.")
        expectNoRoute("I'll see you in Paris next week.")
        expectNoRoute("Please type faster in the meeting.")
        // A trailing command inside a sentence is not a command.
        expectNoRoute("I'll send it to Slack.")
        expectNoRoute("Please don't paste this in Slack.")
        expectNoRoute("Don't type it in the terminal.")
        expectNoRoute("Let me know before you send this to WhatsApp.")
        expectNoRoute("If you want, I can paste it in Slack.")
        expectNoRoute("Type in Figma, change the button color") // Figma is not running
        expectNoRoute("type in terminal")                         // nothing to type
        expectNoRoute("")

        // Normalization.
        TestSupport.expectEqual(VoiceRouting.normalize("The WhatsApp app."), "whatsapp")
        TestSupport.expectEqual(VoiceRouting.resolve("whats app", runningApps: running), .app(whatsapp))
        TestSupport.expectEqual(VoiceRouting.resolve("google", runningApps: []), .googleSearch)
        TestSupport.expectEqual(VoiceRouting.resolve("terminal", runningApps: []), nil)
        TestSupport.expect(VoiceRouting.isTerminal("com.apple.Terminal"), "Terminal is a terminal")
        TestSupport.expect(!VoiceRouting.isTerminal("net.whatsapp.WhatsApp"), "WhatsApp is not a terminal")
    }
}
