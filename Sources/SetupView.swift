import SwiftUI
import AVFoundation
import Combine
import Foundation
import ServiceManagement

private struct SetupProviderSettingsSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Binding var apiBaseURLInput: String
    @Binding var transcriptionAPIURLInput: String
    @Binding var transcriptionAPIKeyInput: String
    var height: CGFloat

    var body: some View {
        VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 8) {
                Text("Advanced Provider Settings")
                    .font(.title2.weight(.semibold))
                Text("Use these fields when pointing \(AppName.displayName) at another OpenAI-compatible provider or when you need custom model IDs.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(20)

            Divider()

            ScrollView {
                ProviderSettingsFields(
                    apiBaseURLInput: $apiBaseURLInput,
                    transcriptionAPIURLInput: $transcriptionAPIURLInput,
                    transcriptionAPIKeyInput: $transcriptionAPIKeyInput,
                    showsModelDescription: true
                )
                .padding(20)
            }

            Divider()

            HStack {
                Spacer()
                Button("Done") {
                    dismiss()
                }
                .keyboardShortcut(.defaultAction)
            }
            .padding(16)
        }
        .frame(width: SetupWindowLayout.providerSheetWidth, height: height)
        .onExitCommand {
            dismiss()
        }
    }
}

struct SetupView: View {
    var onComplete: () -> Void
    @EnvironmentObject var appState: AppState
    @Environment(\.openURL) private var openURL
    private let notypeRepoURL = URL(string: "https://github.com/nishant-Tiwari24/notype")!
    private enum SetupStep: Int, CaseIterable {
        case welcome = 0
        case apiKey
        case micPermission
        case accessibility
        case screenRecording
        case holdShortcut
        case toggleShortcut
        case copyAgainShortcut
        case commandMode
        case vocabulary
        case launchAtLogin
        case overlayStyle
        case testTranscription
        case ready
    }

    @State private var currentStep = SetupStep.welcome
    @State private var micPermissionGranted = false
    @State private var accessibilityGranted = false
    @State private var apiDraft = APIConfigurationDraft()
    @State private var isValidatingKey = false
    @State private var keyValidationError: String?
    @State private var showingProviderSettingsSheet = false
    @State private var setupContentHeight = SetupWindowLayout.preferredContentHeight
    @State private var accessibilityTimer: Timer?
    @State private var screenRecordingTimer: Timer?
    @State private var customVocabularyInput: String = ""
    @StateObject private var githubCache = GitHubMetadataCache.shared

    // Test transcription state
    private enum TestPhase: Equatable {
        case idle, recording, transcribing, done
    }
    @State private var testPhase: TestPhase = .idle
    @State private var testAudioRecorder: AudioRecorder? = nil
    @State private var testAudioLevel: Float = 0.0
    @State private var testTranscript: String = ""
    @State private var testError: String? = nil
    @State private var testAudioLevelCancellable: AnyCancellable? = nil
    @State private var testMicPulsing = false
    @State private var holdShortcutValidationMessage: String?
    @State private var toggleShortcutValidationMessage: String?
    @State private var copyAgainShortcutValidationMessage: String?
    @State private var isCapturingHoldShortcut = false
    @State private var isCapturingToggleShortcut = false
    @State private var isCapturingCopyAgainShortcut = false
    @StateObject private var testHotkeyHarness = SetupTestHotkeyHarness()
    @AppStorage("use_compact_overlay") private var useCompactOverlay = true

    private let totalSteps: [SetupStep] = SetupStep.allCases
    private var isCapturingShortcut: Bool {
        isCapturingHoldShortcut || isCapturingToggleShortcut || isCapturingCopyAgainShortcut
    }

    var body: some View {
        ZStack {
            PaperTexture(tone: .cream).ignoresSafeArea()

            if currentStep == .welcome {
                VStack(spacing: 0) {
                    welcomeStep
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                    footerBar
                }
                .transition(.opacity)
            } else {
                HStack(spacing: 0) {
                    checklistColumn
                        .frame(width: 280)
                        .background(Onboarding.panel)
                    Rectangle().fill(Onboarding.line).frame(width: 1)
                    VStack(spacing: 0) {
                        // Scroll the step when it is taller than the window so the
                        // navigation footer below always stays visible (#342).
                        GeometryReader { proxy in
                            ScrollView(.vertical) {
                                currentStepView
                                    .id(currentStep)
                                    .transition(.asymmetric(
                                        insertion: .opacity.combined(with: .offset(x: 24)),
                                        removal: .opacity
                                    ))
                                    .frame(maxWidth: 420)
                                    .frame(maxWidth: .infinity)
                                    .padding(.horizontal, 36)
                                    .padding(.vertical, 32)
                                    .frame(minHeight: proxy.size.height)
                            }
                        }
                        footerBar
                    }
                }
                .transition(.opacity)
            }
        }
        .frame(width: SetupWindowLayout.contentWidth)
        .font(.retroUI(13.5))
        .environment(\.colorScheme, .light)
        .environment(\.brandAccent, Onboarding.accent)
        .tint(Onboarding.accent)
        .animation(.spring(response: 0.5, dampingFraction: 0.85), value: currentStep)
        .onChange(of: micPermissionGranted) { granted in
            if granted { autoAdvance(from: .micPermission) }
        }
        .onChange(of: accessibilityGranted) { granted in
            if granted { autoAdvance(from: .accessibility) }
        }
        .onChange(of: appState.hasScreenRecordingPermission) { granted in
            if granted { autoAdvance(from: .screenRecording) }
        }
        .frame(
            minHeight: SetupWindowLayout.minimumContentHeight,
            idealHeight: SetupWindowLayout.preferredContentHeight,
            maxHeight: .infinity
        )
        .background(
            GeometryReader { proxy in
                Color.clear
                    .onAppear { setupContentHeight = proxy.size.height }
                    .onChange(of: proxy.size.height) { setupContentHeight = $0 }
            }
        )
        .onAppear {
            apiDraft.present(appState.committedAPIConfiguration)
            isValidatingKey = false
            keyValidationError = nil
            customVocabularyInput = appState.customVocabulary
            checkMicPermission()
            checkAccessibility()
            Task {
                await githubCache.fetchIfNeeded()
            }
        }
        .onDisappear {
            apiDraft.dismiss()
            accessibilityTimer?.invalidate()
            screenRecordingTimer?.invalidate()
            appState.resumeHotkeyMonitoringAfterShortcutCapture()
        }
        .sheet(isPresented: $showingProviderSettingsSheet) {
            SetupProviderSettingsSheet(
                apiBaseURLInput: $apiDraft.baseURL,
                transcriptionAPIURLInput: $apiDraft.transcriptionAPIURL,
                transcriptionAPIKeyInput: $apiDraft.transcriptionAPIKey,
                height: SetupWindowLayout.providerSheetHeight(forParentContentHeight: setupContentHeight)
            )
                .environmentObject(appState)
        }
        .onChange(of: appState.committedAPIConfiguration) { saved in
            apiDraft.reconcile(saved)
            keyValidationError = nil
        }
        .onChange(of: apiDraft.configuration) { _ in
            keyValidationError = nil
        }
        .onChange(of: isCapturingShortcut) { isCapturing in
            if isCapturing {
                appState.suspendHotkeyMonitoringForShortcutCapture()
            } else {
                appState.resumeHotkeyMonitoringAfterShortcutCapture()
            }
        }
    }

    private var footerBar: some View {
        HStack(alignment: .center) {
                    Group {
                        if currentStep != .welcome {
                            Button("Back") {
                                keyValidationError = nil
                                withAnimation {
                                    currentStep = previousStep(currentStep)
                                }
                            }
                            .buttonStyle(NotypeGhostButtonStyle())
                            .disabled(isValidatingKey)
                        }
                    }

                    Spacer()

                    Group {
                        if currentStep != .ready {
                            if currentStep == .apiKey {
                                Button(isValidatingKey ? "Validating..." : "Continue") {
                                    validateAndContinue()
                                }
                                .keyboardShortcut(.defaultAction)
                                .buttonStyle(NotypePrimaryButtonStyle())
                                .disabled(apiDraft.apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || isValidatingKey)
                            } else if currentStep == .vocabulary {
                                Button("Continue") {
                                    saveCustomVocabularyAndContinue()
                                }
                                .keyboardShortcut(.defaultAction)
                                .buttonStyle(NotypePrimaryButtonStyle())
                            } else if currentStep == .testTranscription {
                                HStack(spacing: 10) {
                                    Button("Skip") {
                                        stopTestHotkeyMonitoring()
                                        withAnimation {
                                            currentStep = nextStep(currentStep)
                                        }
                                    }
                                    .buttonStyle(NotypeGhostButtonStyle())

                                    Button("Continue") {
                                        stopTestHotkeyMonitoring()
                                        withAnimation {
                                            currentStep = nextStep(currentStep)
                                        }
                                    }
                                    .keyboardShortcut(.defaultAction)
                                .buttonStyle(NotypePrimaryButtonStyle())
                                    .disabled(testPhase != .done || testTranscript.isEmpty || testError != nil)
                                }
                            } else {
                                Button("Continue") {
                                    withAnimation {
                                        currentStep = nextStep(currentStep)
                                    }
                                }
                                .keyboardShortcut(.defaultAction)
                                .buttonStyle(NotypePrimaryButtonStyle())
                                .disabled(!canContinueFromCurrentStep)
                            }
                        } else {
                            Button("Get Started") {
                                onComplete()
                            }
                            .keyboardShortcut(.defaultAction)
                                .buttonStyle(NotypePrimaryButtonStyle())
                        }
                    }
                }
        .padding(.horizontal, 22)
        .padding(.vertical, 16)
        .overlay(alignment: .top) {
            Rectangle().fill(Onboarding.line).frame(height: 1)
        }
    }

    private enum ChecklistGroup: Int, CaseIterable {
        case apiKey, microphone, accessibility, screen, shortcuts, personalize, tryIt

        var icon: String {
            switch self {
            case .apiKey: return "key.fill"
            case .microphone: return "mic.fill"
            case .accessibility: return "hand.raised.fill"
            case .screen: return "rectangle.dashed"
            case .shortcuts: return "command"
            case .personalize: return "slider.horizontal.3"
            case .tryIt: return "waveform"
            }
        }

        var title: String {
            switch self {
            case .apiKey: return "API key"
            case .microphone: return "Microphone"
            case .accessibility: return "Accessibility"
            case .screen: return "Screen context"
            case .shortcuts: return "Shortcuts"
            case .personalize: return "Personalize"
            case .tryIt: return "Try it"
            }
        }

        var hint: String {
            switch self {
            case .apiKey: return "Paste your Groq key"
            case .microphone: return "To hear you"
            case .accessibility: return "To type for you"
            case .screen: return "To spell things right"
            case .shortcuts: return "Pick your keys"
            case .personalize: return "Words, startup, look"
            case .tryIt: return "Say something"
            }
        }
    }

    private func group(for step: SetupStep) -> ChecklistGroup? {
        switch step {
        case .welcome, .ready: return nil
        case .apiKey: return .apiKey
        case .micPermission: return .microphone
        case .accessibility: return .accessibility
        case .screenRecording: return .screen
        case .holdShortcut, .toggleShortcut, .copyAgainShortcut, .commandMode: return .shortcuts
        case .vocabulary, .launchAtLogin, .overlayStyle: return .personalize
        case .testTranscription: return .tryIt
        }
    }

    private func mark(for item: ChecklistGroup) -> ChecklistMark {
        if currentStep == .ready { return .done }
        guard let current = group(for: currentStep) else { return .pending }
        if item == current { return .active }
        return item.rawValue < current.rawValue ? .done : .pending
    }

    private func caption(for item: ChecklistGroup) -> String {
        switch mark(for: item) {
        case .done:
            switch item {
            case .microphone, .accessibility, .screen: return "Allowed"
            default: return "Done"
            }
        case .active, .pending:
            return item.hint
        }
    }

    private var checklistColumn: some View {
        VStack(alignment: .leading, spacing: 0) {
            MascotView(size: 64)
                .padding(.bottom, 14)
            Text(currentStep == .ready ? "All set." : "Set up \(AppName.displayName)")
                .font(.retroTitle(32))
                .tracking(-0.4)
                .foregroundStyle(Onboarding.ink)
            Text("About a minute. You can change all of this later.")
                .font(.retroUI(13))
                .foregroundStyle(Onboarding.soft)
                .padding(.top, 6)
                .fixedSize(horizontal: false, vertical: true)

            VStack(spacing: 4) {
                ForEach(ChecklistGroup.allCases, id: \.rawValue) { item in
                    ChecklistRow(icon: item.icon, title: item.title, caption: caption(for: item), mark: mark(for: item))
                }
            }
            .padding(.top, 22)

            Spacer(minLength: 0)
        }
        .padding(.horizontal, 20)
        .padding(.top, 40)
        .padding(.bottom, 20)
        .frame(maxHeight: .infinity, alignment: .top)
    }

    /// Like Cap: once a permission lands, hold the granted state for a beat,
    /// then move on by itself.
    private func autoAdvance(from step: SetupStep) {
        guard currentStep == step else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) {
            guard currentStep == step else { return }
            withAnimation { currentStep = nextStep(step) }
        }
    }

    @ViewBuilder
    private var currentStepView: some View {
        switch currentStep {
        case .welcome:
            welcomeStep
        case .apiKey:
            apiKeyStep
        case .micPermission:
            micPermissionStep
        case .accessibility:
            accessibilityStep
        case .screenRecording:
            screenRecordingStep
        case .holdShortcut:
            holdShortcutStep
        case .toggleShortcut:
            toggleShortcutStep
        case .copyAgainShortcut:
            copyAgainShortcutStep
        case .commandMode:
            commandModeStep
        case .vocabulary:
            vocabularyStep
        case .overlayStyle:
            overlayStyleStep
        case .launchAtLogin:
            launchAtLoginStep
        case .testTranscription:
            testTranscriptionStep
        case .ready:
            readyStep
        }
    }

    // MARK: - Steps

    var welcomeStep: some View {
        VStack(spacing: 0) {
            Spacer(minLength: 0)
            WelcomeTypewriter(word: "Welcome")
                .frame(height: 300)
            HStack(spacing: 8) {
                Text("to")
                    .font(.retroUI(16))
                    .foregroundStyle(Onboarding.soft)
                Text("notype")
                    .font(.custom("EB Garamond", size: 34).weight(.medium))
                    .kerning(-0.6)
                    .foregroundStyle(Onboarding.accent)
            }
            .padding(.top, 4)
            Spacer(minLength: 0)
            Button {
                openURL(notypeRepoURL)
            } label: {
                Text("github.com/nishant-Tiwari24/notype")
                    .font(.retroUI(12))
                    .foregroundStyle(Onboarding.faint)
            }
            .buttonStyle(.plain)
            .padding(.bottom, 8)
        }
    }

    var apiKeyStep: some View {
        VStack {
            Spacer(minLength: 0)

            VStack(spacing: 20) {
                StepIcon(systemName: "key.fill")

                Text("API Key")
                    .onboardingTitle()

                Text("Paste a Groq key. It never leaves your Mac.")
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)

                VStack(alignment: .leading, spacing: 10) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Using Groq?")
                            .font(.subheadline.weight(.semibold))
                        VStack(alignment: .leading, spacing: 2) {
                            instructionRow(number: "1", text: "Go to [console.groq.com/keys](https://console.groq.com/keys)")
                            instructionRow(number: "2", text: "Create a free account (if you don't have one)")
                            instructionRow(number: "3", text: "Click **Create API Key** and copy it")
                        }
                    }
                    .padding(10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: 8)
                            .fill(Onboarding.accent.opacity(0.06))
                    )

                    VStack(alignment: .leading, spacing: 6) {
                        Text("API Key")
                            .font(.headline)
                        SecureField("Paste your API key", text: $apiDraft.apiKey)
                            .textFieldStyle(.roundedBorder)
                            .font(.system(.body, design: .monospaced))
                            .disabled(isValidatingKey)

                        if let error = keyValidationError {
                            Label(error, systemImage: "xmark.circle.fill")
                                .foregroundStyle(.red)
                                .font(.caption)
                        }
                    }

                    Button {
                        showingProviderSettingsSheet = true
                    } label: {
                        HStack(spacing: 10) {
                            Image(systemName: "slider.horizontal.3")
                                .foregroundStyle(.secondary)
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Advanced Provider Settings")
                                    .foregroundStyle(.primary)
                                Text("Base URL and model IDs")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            Image(systemName: "arrow.up.right.square")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.secondary)
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 10)
                        .background(
                            RoundedRectangle(cornerRadius: 10)
                                .fill(Color(nsColor: .controlBackgroundColor).opacity(0.55))
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 10)
                                .stroke(Color.primary.opacity(0.06), lineWidth: 1)
                        )
                    }
                    .buttonStyle(.plain)
                    .padding(.top, 8)
                }
            }
            .frame(maxWidth: 440)

            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    var micPermissionStep: some View {
        VStack(spacing: 20) {
            StepIcon(systemName: "mic.fill")

            Text("Microphone Access")
                .onboardingTitle()

            Text("So \(AppName.displayName) can hear you.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            HStack {
                Image(systemName: "mic.fill")
                    .frame(width: 24)
                    .foregroundStyle(Onboarding.accent)
                Text("Microphone")
                Spacer()
                if micPermissionGranted {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(Onboarding.ink)
                    Text("Granted")
                        .foregroundStyle(Onboarding.ink)
                } else {
                    Button("Grant Access") {
                        requestMicPermission()
                    }
                }
            }
            .padding(12)
            .onboardingCard()

        }
    }

    var accessibilityStep: some View {
        VStack(spacing: 20) {
            StepIcon(systemName: "hand.raised.fill")

            Text("Accessibility Access")
                .onboardingTitle()

            Text("So \(AppName.displayName) can type into your apps.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            HStack {
                Image(systemName: "hand.raised.fill")
                    .frame(width: 24)
                    .foregroundStyle(Onboarding.accent)
                Text("Accessibility")
                Spacer()
                if accessibilityGranted {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(Onboarding.ink)
                    Text("Granted")
                        .foregroundStyle(Onboarding.ink)
                } else {
                    Button("Open Settings") {
                        requestAccessibility()
                    }
                }
            }
            .padding(12)
            .onboardingCard()

        }
        .onAppear {
            startAccessibilityPolling()
        }
        .onDisappear {
            accessibilityTimer?.invalidate()
        }
    }

    var screenRecordingStep: some View {
        VStack(spacing: 20) {
            StepIcon(systemName: "camera.viewfinder")

            Text("Screen Recording")
                .onboardingTitle()

            Text("Lets \(AppName.displayName) spell names and terms right for the app you're in.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            HStack {
                Image(systemName: "camera.viewfinder")
                    .frame(width: 24)
                    .foregroundStyle(Onboarding.accent)
                Text("Screen Recording")
                Spacer()
                if appState.hasScreenRecordingPermission {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(Onboarding.ink)
                    Text("Granted")
                        .foregroundStyle(Onboarding.ink)
                } else {
                    Button("Grant Access") {
                        appState.requestScreenCapturePermission()
                    }
                }
            }
            .padding(12)
            .onboardingCard()

        }
        .onAppear {
            startScreenRecordingPolling()
        }
        .onDisappear {
            screenRecordingTimer?.invalidate()
        }
    }

    var holdShortcutStep: some View {
        VStack(spacing: 20) {
            StepIcon(systemName: "keyboard.fill")

            Text("Hold to Talk Shortcut")
                .onboardingTitle()

            Text("Choose the shortcut you want to hold while speaking.\nRelease it to stop unless you latch into tap mode later, or disable hold-to-talk entirely.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            ShortcutRoleSection(
                role: .hold,
                selection: appState.holdShortcut,
                validationMessage: holdShortcutValidationMessage,
                isCapturing: $isCapturingHoldShortcut,
                onSelect: { binding in
                    holdShortcutValidationMessage = appState.setShortcut(binding, for: .hold)
                }
            )
                .padding(.top, 10)

            if appState.holdShortcut.usesFnKey {
                Text("Tip: If Fn opens Emoji picker, go to System Settings > Keyboard and change \"Press fn key to\" to \"Do Nothing\".")
                    .font(.caption)
                    .foregroundStyle(.orange)
                    .multilineTextAlignment(.center)
            }

        }
    }

    var toggleShortcutStep: some View {
        VStack(spacing: 20) {
            StepIcon(systemName: "switch.2")

            Text("Tap to Toggle Shortcut")
                .onboardingTitle()

            Text("Choose the shortcut you want to tap once to start dictating and tap again to stop.\nIf this shortcut becomes active while you are holding the hold shortcut, \(AppName.displayName) latches into tap mode. You can also disable tap-to-toggle entirely.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            ShortcutRoleSection(
                role: .toggle,
                selection: appState.toggleShortcut,
                validationMessage: toggleShortcutValidationMessage,
                isCapturing: $isCapturingToggleShortcut,
                onSelect: { binding in
                    toggleShortcutValidationMessage = appState.setShortcut(binding, for: .toggle)
                }
            )
                .padding(.top, 10)

            if appState.toggleShortcut.usesFnKey {
                Text("Tip: If Fn opens Emoji picker, go to System Settings > Keyboard and change \"Press fn key to\" to \"Do Nothing\".")
                    .font(.caption)
                    .foregroundStyle(.orange)
                    .multilineTextAlignment(.center)
            }

        }
    }

    var copyAgainShortcutStep: some View {
        VStack(spacing: 20) {
            StepIcon(systemName: "doc.on.clipboard")

            Text("Paste Again Shortcut")
                .onboardingTitle()

            Text("Optional. Choose a shortcut to paste your last transcript again into the active text field, without opening the menu bar. Leave disabled if you do not want one.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            ShortcutRoleSection(
                role: .copyAgain,
                selection: appState.copyAgainShortcut,
                validationMessage: copyAgainShortcutValidationMessage,
                isCapturing: $isCapturingCopyAgainShortcut,
                onSelect: { binding in
                    copyAgainShortcutValidationMessage = appState.setShortcut(binding, for: .copyAgain)
                }
            )
                .padding(.top, 10)

            if appState.copyAgainShortcut.usesFnKey {
                Text("Tip: If Fn opens Emoji picker, go to System Settings > Keyboard and change \"Press fn key to\" to \"Do Nothing\".")
                    .font(.caption)
                    .foregroundStyle(.orange)
                    .multilineTextAlignment(.center)
            }
        }
    }

    var vocabularyStep: some View {
        VStack(spacing: 20) {
            StepIcon(systemName: "text.book.closed.fill")

            Text("Custom Vocabulary")
                .onboardingTitle()

            Text("Add words and phrases that should be preserved in post-processing.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            VStack(alignment: .leading, spacing: 8) {
                Text("Vocabulary")
                    .font(.headline)

                TextEditor(text: $customVocabularyInput)
                    .font(.system(.body, design: .monospaced))
                    .frame(minHeight: 130, idealHeight: 240)
                    .overlay(
                        RoundedRectangle(cornerRadius: 8)
                            .stroke(Color.secondary.opacity(0.3), lineWidth: 1)
                    )

                Text("Separate entries with commas, new lines, or semicolons.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

        }
    }

    var commandModeStep: some View {
        VStack(spacing: 20) {
            StepIcon(systemName: "pencil")

            Text("Edit Mode")
                .onboardingTitle()

            Text("Transform selected text with a spoken instruction instead of dictating over it.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            VStack(alignment: .leading, spacing: 14) {
                Toggle("Enable Edit Mode", isOn: Binding(
                    get: { appState.isCommandModeEnabled },
                    set: { newValue in
                        _ = appState.setCommandModeEnabled(newValue)
                    }
                ))

                Picker("Invocation Style", selection: Binding(
                    get: { appState.commandModeStyle },
                    set: { newValue in
                        _ = appState.setCommandModeStyle(newValue)
                    }
                )) {
                    ForEach(CommandModeStyle.allCases) { style in
                        Text(style.title).tag(style)
                    }
                }
                .pickerStyle(.segmented)
                .disabled(!appState.isCommandModeEnabled)

                Group {
                    switch appState.commandModeStyle {
                    case .automatic:
                        Text("Automatic mode uses your normal dictation shortcut. If text is selected, \(AppName.displayName) transforms that selection instead of dictating new text.")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    case .manual:
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Manual mode only triggers when you hold an extra modifier together with your normal dictation shortcut.")
                                .font(.callout)
                                .foregroundStyle(.secondary)
                                .fixedSize(horizontal: false, vertical: true)

                            Picker("Extra Modifier", selection: Binding(
                                get: { appState.commandModeManualModifier },
                                set: { newValue in
                                    _ = appState.setCommandModeManualModifier(newValue)
                                }
                            )) {
                                ForEach(CommandModeManualModifier.allCases) { modifier in
                                    Text(modifier.title).tag(modifier)
                                }
                            }
                            .disabled(!appState.isCommandModeEnabled || appState.commandModeStyle != .manual)
                        }
                    }
                }
                .opacity(appState.isCommandModeEnabled ? 1 : 0.5)

                if let validationMessage = appState.commandModeManualModifierValidationMessage {
                    Label(validationMessage, systemImage: "xmark.circle.fill")
                        .font(.caption)
                        .foregroundStyle(.red)
                }
            }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .onboardingCard()
        }
    }

    var launchAtLoginStep: some View {
        VStack(spacing: 20) {
            StepIcon(systemName: "sunrise.fill")

            Text("Launch at Login")
                .onboardingTitle()

            Text("Start \(AppName.displayName) automatically when you log in so it's always ready.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            HStack {
                Image(systemName: "sunrise.fill")
                    .frame(width: 24)
                    .foregroundStyle(Onboarding.accent)
                Toggle("Launch \(AppName.displayName) at login", isOn: $appState.launchAtLogin)
            }
            .padding(12)
            .onboardingCard()

        }
    }

    var overlayStyleStep: some View {
        VStack(spacing: 20) {
            StepIcon(systemName: "rectangle.dashed")

            Text("Recording overlay style")
                .onboardingTitle()

            Text("Choose how the recording indicator looks while \(AppName.displayName) is dictating. You can change this later in Settings.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)

            VStack(spacing: 10) {
                OverlayStyleOptionRow(
                    title: "Minimalist menu-bar overlay",
                    subtitle: "Two slim wings flank the camera notch and stay inside the menu bar. Never covers app tabs or toolbars.",
                    isMinimalist: true,
                    selection: $useCompactOverlay
                )
                OverlayStyleOptionRow(
                    title: "Drop-down pill",
                    subtitle: "Single pill hangs below the menu bar during recording. Larger and more visible, but covers a thin strip of whatever app is active.",
                    isMinimalist: false,
                    selection: $useCompactOverlay
                )
            }
            .padding(.top, 6)
        }
    }

    var testTranscriptionStep: some View {
        VStack(spacing: 20) {
            // Microphone picker
            VStack(spacing: 4) {
                Picker("Microphone:", selection: $appState.selectedMicrophoneID) {
                    Text("System Default").tag("default")
                    ForEach(appState.availableMicrophones) { device in
                        Text(device.name).tag(device.uid)
                    }
                }
                .frame(maxWidth: 340)

                Text("You can change this later in the menu bar or settings.")
                    .font(.caption2)
                    .foregroundStyle(.tertiary)
            }

            Spacer()

            Group {
                switch testPhase {
                case .idle:
                    VStack(spacing: 20) {
                        StepIcon(systemName: "mic.fill")
                            .scaleEffect(testMicPulsing ? 1.15 : 1.0)
                            .animation(.easeInOut(duration: 1.0).repeatForever(autoreverses: true), value: testMicPulsing)

                        Text("Let's Try It Out!")
                            .onboardingTitle()

                        Text(testShortcutPrompt)
                            .font(.headline)
                            .padding(.horizontal, 16)
                            .padding(.vertical, 10)
                            .background(Onboarding.accent.opacity(0.1))
                            .cornerRadius(10)

                        Text("Say anything — a sentence or two is perfect.")
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                    }

                case .recording:
                    VStack(spacing: 20) {
                        ZStack {
                            Circle()
                                .fill(Onboarding.accent.opacity(0.65))
                                .frame(width: 100, height: 100)

                            Circle()
                                .stroke(Onboarding.accent.opacity(0.8), lineWidth: 3)
                                .frame(width: 100, height: 100)
                                .shadow(color: Onboarding.accent.opacity(0.5), radius: 10)

                            WaveformView(audioLevel: testAudioLevel)
                        }

                        Text("Listening...")
                            .font(.title2)
                            .fontWeight(.semibold)
                            .foregroundStyle(Onboarding.accent)
                    }

                case .transcribing:
                    VStack(spacing: 20) {
                        InlineTranscribingDots()

                        Text("Transcribing...")
                            .font(.title2)
                            .fontWeight(.semibold)
                            .foregroundStyle(.secondary)
                    }

                case .done:
                    VStack(spacing: 16) {
                        StepIcon(systemName: "checkmark.circle.fill")

                        if let error = testError {
                            Text("Something went wrong")
                                .font(.title2)
                                .fontWeight(.semibold)

                            Text(error)
                                .font(.callout)
                                .foregroundStyle(.secondary)
                                .multilineTextAlignment(.center)

                            Text(retryShortcutPrompt)
                                .font(.callout)
                                .foregroundStyle(.secondary)
                        } else if testTranscript.isEmpty {
                            Text("No speech detected")
                                .font(.title2)
                                .fontWeight(.semibold)
                                .foregroundStyle(.secondary)

                            Text(retryShortcutPrompt)
                                .font(.callout)
                                .foregroundStyle(.secondary)
                        } else {
                            Text("Perfect — \(AppName.displayName) is ready to go.")
                                .font(.title2)
                                .fontWeight(.semibold)

                            Text(testTranscript)
                                .font(.body)
                                .padding(12)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .onboardingCard()
                                .transition(.move(edge: .bottom).combined(with: .opacity))

                            Text(retryShortcutPrompt)
                                .font(.callout)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
            }
            .transition(.opacity)
            .id(testPhase)

            Spacer()
        }
        .onAppear {
            appState.refreshAvailableMicrophones()
            testMicPulsing = true
            startTestHotkeyMonitoring()
        }
        .onDisappear {
            stopTestHotkeyMonitoring()
        }
    }

    var readyStep: some View {
        VStack(spacing: 20) {
            StepIcon(systemName: "checkmark.circle.fill")

            Text("You're All Set!")
                .onboardingTitle()

            Text("\(AppName.displayName) lives in your menu bar.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)

            VStack(alignment: .leading, spacing: 12) {
                if appState.hasEnabledHoldShortcut {
                    HowToRow(icon: "keyboard", text: "Hold \(appState.holdShortcut.displayName) to record")
                }
                if appState.hasEnabledToggleShortcut {
                    HowToRow(icon: "switch.2", text: "Tap \(appState.toggleShortcut.displayName) to start and stop")
                }
                if appState.hasEnabledHoldShortcut && appState.hasEnabledToggleShortcut {
                    HowToRow(icon: "arrow.triangle.branch", text: "While holding, press the toggle shortcut to latch on")
                }
                if appState.isCommandModeEnabled {
                    switch appState.commandModeStyle {
                    case .automatic:
                        HowToRow(icon: "wand.and.stars", text: "With text selected, your normal shortcut transforms the selection")
                    case .manual:
                        HowToRow(
                            icon: "wand.and.stars",
                            text: "Hold \(appState.commandModeManualModifier.title) with your normal shortcut to transform selected text"
                        )
                    }
                }
                HowToRow(icon: "doc.on.clipboard", text: "Text is typed at your cursor & copied")
            }
            .padding(.top, 10)

        }
    }

    var stepIndicator: some View {
        HStack(spacing: 8) {
            ForEach(totalSteps, id: \.rawValue) { step in
                Circle()
                    .fill(step == currentStep ? Onboarding.accent : Color.gray.opacity(0.3))
                    .frame(width: 8, height: 8)
            }
        }
    }

    private var canContinueFromCurrentStep: Bool {
        switch currentStep {
        case .micPermission:
            return micPermissionGranted
        case .accessibility:
            return accessibilityGranted
        case .screenRecording:
            return appState.hasScreenRecordingPermission
        case .testTranscription:
            return testPhase == .done && !testTranscript.isEmpty && testError == nil
        default:
            return true
        }
    }

    private var testShortcutPrompt: String {
        switch (appState.hasEnabledHoldShortcut, appState.hasEnabledToggleShortcut) {
        case (true, true):
            return "Hold \(appState.holdShortcut.displayName) or tap \(appState.toggleShortcut.displayName)"
        case (true, false):
            return "Hold \(appState.holdShortcut.displayName)"
        case (false, true):
            return "Tap \(appState.toggleShortcut.displayName)"
        case (false, false):
            return "Use Start Dictating from the menu bar"
        }
    }

    private var retryShortcutPrompt: String {
        "\(testShortcutPrompt) to try again"
    }

    // MARK: - Helpers

    private func instructionRow(number: String, text: LocalizedStringKey) -> some View {
        HStack(alignment: .top, spacing: 6) {
            Text(number + ".")
                .font(.subheadline.monospacedDigit())
                .foregroundStyle(.secondary)
                .frame(width: 16, alignment: .trailing)
            Text(text)
                .font(.subheadline)
                .tint(Onboarding.accent)
        }
    }

    // MARK: - Actions

    func validateAndContinue() {
        guard !isValidatingKey else { return }
        let submission = apiDraft.submission
        isValidatingKey = true
        keyValidationError = nil

        Task { @MainActor in
            var accepted: ValidatedAPIConfiguration?
            let valid = await APIConfigurationSaveFlow.validateAndApply(
                apiKey: submission.configuration.apiKey,
                baseURL: submission.configuration.baseURL,
                transcriptionAPIURL: submission.configuration.transcriptionAPIURL,
                transcriptionAPIKey: submission.configuration.transcriptionAPIKey
            ) { configuration in
                if apiDraft.accept(configuration, for: submission) {
                    accepted = configuration
                }
                appState.updateAPIConfiguration(
                    apiKey: configuration.apiKey,
                    baseURL: configuration.baseURL,
                    transcriptionAPIURL: configuration.transcriptionAPIURL,
                    transcriptionAPIKey: configuration.transcriptionAPIKey
                )
            }
            guard apiDraft.isCurrent(submission) else { return }
            isValidatingKey = false
            if valid {
                if let accepted, apiDraft.configuration == accepted,
                   appState.committedAPIConfiguration == accepted, currentStep == .apiKey {
                    withAnimation { currentStep = nextStep(currentStep) }
                }
            } else if apiDraft.matches(submission) {
                keyValidationError = "Validation failed. Please check your API key and provider settings, then try again."
            }
        }
    }

    func saveCustomVocabularyAndContinue() {
        appState.customVocabulary = customVocabularyInput.trimmingCharacters(in: .whitespacesAndNewlines)
        withAnimation {
            currentStep = nextStep(currentStep)
        }
    }

    private func previousStep(_ step: SetupStep) -> SetupStep {
        let previous = SetupStep(rawValue: step.rawValue - 1)
        return previous ?? .welcome
    }

    private func nextStep(_ step: SetupStep) -> SetupStep {
        let next = SetupStep(rawValue: step.rawValue + 1)
        return next ?? .ready
    }

    func checkMicPermission() {
        switch AVCaptureDevice.authorizationStatus(for: .audio) {
        case .authorized:
            micPermissionGranted = true
        default:
            break
        }
    }

    func requestMicPermission() {
        appState.requestMicrophoneAccess { granted in
            micPermissionGranted = granted
        }
    }

    func checkAccessibility() {
        accessibilityGranted = AXIsProcessTrusted()
    }

    func startAccessibilityPolling() {
        accessibilityTimer?.invalidate()
        accessibilityTimer = Timer.scheduledTimer(withTimeInterval: 1.0, repeats: true) { _ in
            DispatchQueue.main.async {
                checkAccessibility()
            }
        }
    }

    func requestAccessibility() {
        appState.openAccessibilitySettings()
    }

    func startScreenRecordingPolling() {
        screenRecordingTimer?.invalidate()
        screenRecordingTimer = Timer.scheduledTimer(withTimeInterval: 1.0, repeats: true) { _ in
            DispatchQueue.main.async {
                appState.hasScreenRecordingPermission = CGPreflightScreenCaptureAccess()
            }
        }
    }

    // MARK: - Test Transcription

    private func startTestHotkeyMonitoring() {
        testHotkeyHarness.onAction = { action in
            switch action {
            case .start:
                guard testPhase == .idle || testPhase == .done else { return }
                if testPhase == .done {
                    resetTest()
                }
                do {
                    let recorder = AudioRecorder()
                    recorder.onRecordingFailure = { [weak recorder] error in
                        guard let recorder else { return }
                        Task { @MainActor in
                            testAudioLevelCancellable?.cancel()
                            testAudioLevelCancellable = nil
                            testAudioLevel = 0.0
                            testHotkeyHarness.isTranscribing = false
                            testAudioRecorder = nil
                            testError = error.localizedDescription
                            withAnimation(.spring(response: 0.4, dampingFraction: 0.8)) {
                                testPhase = .done
                            }
                            recorder.cleanup()
                        }
                    }
                    try recorder.startRecording(deviceUID: appState.selectedMicrophoneID)
                    testAudioRecorder = recorder
                    testError = nil
                    testAudioLevelCancellable = recorder.$audioLevel
                        .receive(on: DispatchQueue.main)
                        .sink { level in
                            testAudioLevel = level
                        }
                    withAnimation(.spring(response: 0.4, dampingFraction: 0.8)) {
                        testPhase = .recording
                    }
                } catch {
                    testHotkeyHarness.resetSession()
                    testError = error.localizedDescription
                    withAnimation(.spring(response: 0.4, dampingFraction: 0.8)) {
                        testPhase = .done
                    }
                }

            case .stop:
                guard testPhase == .recording, let recorder = testAudioRecorder else { return }
                testAudioLevelCancellable?.cancel()
                testAudioLevelCancellable = nil
                testAudioLevel = 0.0
                testHotkeyHarness.isTranscribing = true

                withAnimation(.spring(response: 0.4, dampingFraction: 0.8)) {
                    testPhase = .transcribing
                }
                recorder.stopRecording { url in
                    guard let url else {
                        Task { @MainActor in
                            testHotkeyHarness.isTranscribing = false
                            testAudioRecorder = nil
                            if testError == nil {
                                testError = "No audio file was created."
                            }
                            withAnimation(.spring(response: 0.4, dampingFraction: 0.8)) {
                                testPhase = .done
                            }
                            recorder.cleanup()
                        }
                        return
                    }

                    Task {
                        do {
                            let service = try appState.makeTranscriptionService()
                            let transcript = try await service.transcribe(fileURL: url)
                            await MainActor.run {
                                testHotkeyHarness.isTranscribing = false
                                testAudioRecorder = nil
                                testTranscript = transcript
                                withAnimation(.spring(response: 0.5, dampingFraction: 0.7)) {
                                    testPhase = .done
                                }
                            }
                        } catch {
                            await MainActor.run {
                                testHotkeyHarness.isTranscribing = false
                                testAudioRecorder = nil
                                testError = error.localizedDescription
                                withAnimation(.spring(response: 0.5, dampingFraction: 0.7)) {
                                    testPhase = .done
                                }
                            }
                        }
                        await MainActor.run {
                            recorder.cleanup()
                        }
                    }
                }

            case .switchedToToggle, .awaitDoubleTap:
                break
            }
        }

        do {
            try testHotkeyHarness.start(configuration: ShortcutConfiguration(
                hold: appState.holdShortcut,
                toggle: appState.toggleShortcut
            ), startDelay: appState.shortcutStartDelay)
        } catch {
            testError = error.localizedDescription
            testPhase = .done
        }
    }

    private func stopTestHotkeyMonitoring() {
        testHotkeyHarness.stop()
        testAudioLevelCancellable?.cancel()
        testAudioLevelCancellable = nil
        if let recorder = testAudioRecorder, recorder.isRecording {
            recorder.cancelRecording()
        }
        testAudioRecorder = nil
    }

    private func resetTest() {
        testPhase = .idle
        testTranscript = ""
        testError = nil
        testAudioLevel = 0.0
        testMicPulsing = true
        testHotkeyHarness.isTranscribing = false
        testHotkeyHarness.resetSession()
        if let recorder = testAudioRecorder {
            if recorder.isRecording {
                recorder.cancelRecording()
            }
            testAudioRecorder = nil
        }
    }

}

struct GitHubRepoInfo: Decodable {
    let stargazersCount: Int

    private enum CodingKeys: String, CodingKey {
        case stargazersCount = "stargazers_count"
    }
}

struct GitHubStarRecord: Decodable, Identifiable {
    let user: GitHubStarUser

    var id: Int {
        user.id
    }
}

struct GitHubStarUser: Decodable {
    let id: Int
    let login: String
    let avatarUrl: URL
    let htmlUrl: URL

    /// Avatar URL resized to 44px (2x for 22pt display) for efficient loading
    var avatarThumbnailUrl: URL {
        // GitHub avatar URLs already have query params, so append with &
        let separator = avatarUrl.absoluteString.contains("?") ? "&" : "?"
        return URL(string: avatarUrl.absoluteString + "\(separator)s=44") ?? avatarUrl
    }

    private enum CodingKeys: String, CodingKey {
        case id
        case login
        case avatarUrl = "avatar_url"
        case htmlUrl = "html_url"
    }
}

struct GitHubContributor: Decodable, Identifiable {
    let id: Int
    let login: String
    let avatarUrl: URL
    let htmlUrl: URL

    var avatarThumbnailUrl: URL {
        let separator = avatarUrl.absoluteString.contains("?") ? "&" : "?"
        return URL(string: avatarUrl.absoluteString + "\(separator)s=44") ?? avatarUrl
    }

    private enum CodingKeys: String, CodingKey {
        case id
        case login
        case avatarUrl = "avatar_url"
        case htmlUrl = "html_url"
    }
}

@MainActor
class GitHubMetadataCache: ObservableObject {
    static let shared = GitHubMetadataCache()

    @Published var starCount: Int?
    @Published var recentStargazers: [GitHubStarRecord] = []
    @Published var recentContributors: [GitHubContributor] = []
    @Published var isLoading = true

    private var lastFetchDate: Date?
    private let cacheDuration: TimeInterval = 5 * 60 // 5 minutes
    private let repoAPIURL = URL(string: "https://api.github.com/repos/nishant-Tiwari24/notype")!

    private init() {}

    func fetchIfNeeded() async {
        if let lastFetch = lastFetchDate, Date().timeIntervalSince(lastFetch) < cacheDuration {
            return
        }

        isLoading = true

        do {
            let repoResult = try await URLSession.shared.data(from: repoAPIURL)
            guard let repoHTTP = repoResult.1 as? HTTPURLResponse,
                  (200..<300).contains(repoHTTP.statusCode) else {
                throw URLError(.badServerResponse)
            }
            let count = try JSONDecoder().decode(GitHubRepoInfo.self, from: repoResult.0).stargazersCount

            var recent: [GitHubStarRecord] = []
            if count > 0 {
                let perPage = 100
                let lastPage = max(1, Int(ceil(Double(count) / Double(perPage))))
                let stargazersURL = URL(string: "https://api.github.com/repos/nishant-Tiwari24/notype/stargazers?per_page=\(perPage)&page=\(lastPage)")!
                var request = URLRequest(url: stargazersURL)
                request.setValue("application/vnd.github.v3.star+json", forHTTPHeaderField: "Accept")
                let starredResult = try await URLSession.shared.data(for: request)
                if let starredHTTP = starredResult.1 as? HTTPURLResponse,
                   (200..<300).contains(starredHTTP.statusCode) {
                    let all = try JSONDecoder().decode([GitHubStarRecord].self, from: starredResult.0)
                    recent = Array(all.suffix(15).reversed())
                }
            }

            var contributors: [GitHubContributor] = []
            let contributorsURL = URL(string: "https://api.github.com/repos/nishant-Tiwari24/notype/contributors?per_page=15")!
            do {
                let contributorsResult = try await URLSession.shared.data(from: contributorsURL)
                if let contribHTTP = contributorsResult.1 as? HTTPURLResponse,
                   (200..<300).contains(contribHTTP.statusCode) {
                    contributors = try JSONDecoder().decode([GitHubContributor].self, from: contributorsResult.0)
                }
            } catch {
                contributors = []
            }

            starCount = count
            recentStargazers = recent
            recentContributors = contributors
            isLoading = false
            lastFetchDate = Date()
        } catch {
            isLoading = false
        }
    }
}

private struct InlineTranscribingDots: View {
    @State private var activeDot = 0
    let timer = Timer.publish(every: 0.4, on: .main, in: .common).autoconnect()

    var body: some View {
        HStack(spacing: 8) {
            ForEach(0..<3, id: \.self) { index in
                Circle()
                    .fill(Color.notype.opacity(activeDot == index ? 1.0 : 0.3))
                    .frame(width: 12, height: 12)
                    .scaleEffect(activeDot == index ? 1.3 : 1.0)
                    .animation(.easeInOut(duration: 0.3), value: activeDot)
            }
        }
        .onReceive(timer) { _ in
            activeDot = (activeDot + 1) % 3
        }
    }
}

struct HowToRow: View {
    let icon: String
    let text: String

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: icon)
                .frame(width: 24)
                .foregroundStyle(Color.notype)
            Text(text)
                .foregroundStyle(.secondary)
        }
    }
}

/// Mini visual preview of one overlay style for the setup-flow option cards.
/// Stylized MacBook top edge with the recording UI drawn as wings or pill.
struct OverlayStylePreview: View {
    let isMinimalist: Bool

    private let frameWidth: CGFloat = 110
    private let frameHeight: CGFloat = 56
    private let menuBarHeight: CGFloat = 8
    private let notchWidth: CGFloat = 26
    private let notchHeight: CGFloat = 8

    var body: some View {
        ZStack(alignment: .top) {
            // Screen background — represents the host app behind the bar.
            RoundedRectangle(cornerRadius: 6)
                .fill(Color(nsColor: .windowBackgroundColor))
                .overlay(
                    RoundedRectangle(cornerRadius: 6)
                        .stroke(Color.primary.opacity(0.15), lineWidth: 0.5)
                )

            // Menu bar strip.
            Rectangle()
                .fill(Color.primary.opacity(0.10))
                .frame(height: menuBarHeight)

            // Tab strip stand-in below menu bar (so collisions read).
            HStack(spacing: 3) {
                ForEach(0..<5, id: \.self) { _ in
                    RoundedRectangle(cornerRadius: 1.5)
                        .fill(Color.primary.opacity(0.18))
                        .frame(height: 5)
                }
            }
            .padding(.horizontal, 6)
            .padding(.top, menuBarHeight + 4)

            // Notch (always visible).
            UnevenRoundedRectangle(
                topLeadingRadius: 0,
                bottomLeadingRadius: 3,
                bottomTrailingRadius: 3,
                topTrailingRadius: 0
            )
            .fill(Color.black)
            .frame(width: notchWidth, height: notchHeight)

            // Style-specific overlay rendering.
            if isMinimalist {
                // Two slim wings flanking the notch, inside menu bar height.
                HStack(spacing: notchWidth) {
                    UnevenRoundedRectangle(
                        topLeadingRadius: 0,
                        bottomLeadingRadius: 3,
                        bottomTrailingRadius: 0,
                        topTrailingRadius: 0
                    )
                    .fill(Color.black)
                    .frame(width: 16, height: notchHeight)

                    UnevenRoundedRectangle(
                        topLeadingRadius: 0,
                        bottomLeadingRadius: 0,
                        bottomTrailingRadius: 3,
                        topTrailingRadius: 0
                    )
                    .fill(Color.black)
                    .frame(width: 16, height: notchHeight)
                }
            } else {
                // Drop-down pill hanging below the menu bar from the notch.
                UnevenRoundedRectangle(
                    topLeadingRadius: 0,
                    bottomLeadingRadius: 5,
                    bottomTrailingRadius: 5,
                    topTrailingRadius: 0
                )
                .fill(Color.black)
                .frame(width: notchWidth + 10, height: notchHeight + 12)
            }
        }
        .frame(width: frameWidth, height: frameHeight)
        .clipShape(RoundedRectangle(cornerRadius: 6))
    }
}

/// Shared picker row used by both Setup and Settings so the UI matches in both.
struct OverlayStyleOptionRow: View {
    let title: String
    let subtitle: String
    let isMinimalist: Bool
    @Binding var selection: Bool

    var body: some View {
        let isSelected = (selection == isMinimalist)
        Button(action: {
            selection = isMinimalist
        }) {
            HStack(alignment: .center, spacing: 14) {
                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .font(.system(size: 20))
                    .foregroundStyle(isSelected ? Color.notype : Color.secondary)

                OverlayStylePreview(isMinimalist: isMinimalist)

                VStack(alignment: .leading, spacing: 4) {
                    Text(title)
                        .font(.headline)
                        .foregroundStyle(.primary)
                    Text(subtitle)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer()
            }
            .padding(14)
            .background(
                RoundedRectangle(cornerRadius: 8)
                    .fill(Color(nsColor: .controlBackgroundColor))
                    .overlay(
                        RoundedRectangle(cornerRadius: 8)
                            .stroke(isSelected ? Color.notype : Color.clear, lineWidth: 2)
                    )
            )
        }
        .buttonStyle(.plain)
    }
}
