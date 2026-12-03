import SwiftUI

@MainActor
final class Discovery: ObservableObject {
    let api: SearchAPI
    @Published var samples: [Sample] = []
    @Published private(set) var result: SearchResult?
    @Published private(set) var focus = Focus.full
    @Published private(set) var filters = Filters()
    @Published private(set) var appliedFocus = Focus.full
    private var appliedFilters = Filters()
    @Published private(set) var available = Focus.allCases
    @Published var message: String?
    @Published private(set) var loading = false
    @Published var showingResults = false
    private var source: Source?
    private var recovered = false
    private var blockedUntil: Date?
    private var task: Task<Void, Never>?
    private var sequence = 0

    init(api: SearchAPI = .configured()) {
        self.api = api
        if api.fixture { available = [.full, .bodice] }
    }

    func gallery() async {
        guard canRequest() else { return }
        do { samples = try await api.gallery() }
        catch {
            if !Task.isCancelled {
                rememberRateLimit(error)
                message = error.localizedDescription
            }
        }
    }

    private func canRequest() -> Bool {
        if let blockedUntil, blockedUntil > Date() {
            message = "Please wait \(Int(ceil(blockedUntil.timeIntervalSinceNow))) seconds before searching."
            return false
        }
        return true
    }

    private func rememberRateLimit(_ error: Error) {
        if let retry = (error as? ServiceFailure)?.retryAfter {
            blockedUntil = Date().addingTimeInterval(retry)
        }
    }

    func search(_ source: Source, focus: Focus = .full) {
        request(source, focus: focus, filters: Filters(), session: nil)
    }

    func refine(focus: Focus, filters: Filters) {
        guard let source, let session = result?.querySessionId else { return }
        request(source, focus: focus, filters: filters, session: session)
    }

    func closeResults() {
        sequence += 1
        task?.cancel()
        task = nil
        loading = false
        showingResults = false
        source = nil
        result = nil
        available = api.fixture ? [.full, .bodice] : Focus.allCases
        focus = .full
        filters = Filters()
        appliedFilters = Filters()
        appliedFocus = .full
        message = nil
    }

    func cancelRequest() {
        sequence += 1
        task?.cancel()
        task = nil
        loading = false
        focus = appliedFocus
        filters = appliedFilters
    }

    private func request(_ requestedSource: Source, focus next: Focus, filters intended: Filters, session: String?) {
        guard canRequest() else { return }
        sequence += 1
        let id = sequence
        task?.cancel()
        focus = next
        filters = intended
        message = nil
        loading = true
        task = Task {
            defer { if id == sequence { loading = false } }
            do {
                let updated: SearchResult
                var chosenFocus = next
                var initialRegions = api.fixture ? [.full, .bodice] : Focus.allCases
                if let session {
                    do { updated = try await api.refine(session: session, focus: next, filters: intended) }
                    catch let error as ServiceFailure where error.code == "SESSION_EXPIRED" && !recovered {
                        try Task.checkCancellation()
                        guard id == sequence else { return }
                        recovered = true
                        updated = try await api.analyze(requestedSource, focus: next, filters: intended)
                    }
                } else {
                    do { updated = try await api.analyze(requestedSource, focus: next, filters: intended) }
                    catch let failure as ServiceFailure where failure.code == "REGION_UNAVAILABLE" {
                        guard case .sample = requestedSource,
                              let regions = failure.availableFocusRegions?.compactMap(Focus.init(rawValue:)),
                              let fallback = regions.first(where: { $0 != next }) else { throw failure }
                        try Task.checkCancellation()
                        guard id == sequence else { return }
                        initialRegions = regions
                        chosenFocus = fallback
                        updated = try await api.analyze(requestedSource, focus: fallback, filters: intended)
                    }
                }
                try Task.checkCancellation()
                guard id == sequence else { return }
                if session == nil {
                    recovered = false
                    available = initialRegions
                }
                focus = chosenFocus
                source = requestedSource
                result = updated
                appliedFocus = chosenFocus
                appliedFilters = intended
                showingResults = true
            } catch {
                guard !Task.isCancelled, id == sequence else { return }
                focus = appliedFocus
                filters = appliedFilters
                if let failure = error as? ServiceFailure {
                    rememberRateLimit(failure)
                    if failure.code == "ARCHETYPE_UNAVAILABLE" {
                        samples = samples.filter { sample in
                            if case .sample(let slug) = requestedSource { return sample.slug != slug }
                            return true
                        }
                        await gallery()
                        guard !Task.isCancelled, id == sequence else { return }
                    }
                    if let regions = failure.availableFocusRegions { available = regions.compactMap(Focus.init(rawValue:)) }
                }
                message = error.localizedDescription
            }
        }
    }
}

struct FilterSheet: View {
    @Environment(\.dismiss) var dismiss
    @State var filters: Filters
    let apply: (Filters) -> Void
    static let formats = [("pdf_a4_letter", "Home-print PDF"), ("pdf_a0", "Copyshop PDF"), ("projector", "Projector"), ("paper_envelope", "Paper pattern")]
    static let skills = [("confident_beginner", "Confident beginner"), ("intermediate", "Intermediate"), ("advanced_couture", "Advanced couture")]

    var body: some View {
        NavigationStack {
            Form {
                Section("Measurements in inches") {
                    measurement("Full bust", value: $filters.userBustIn)
                    measurement("Full hip", value: $filters.userHipIn)
                }
                Picker("Fabric", selection: $filters.substrate) {
                    Text("Any").tag(nil as String?)
                    Text("Woven").tag("woven" as String?)
                    Text("Knit").tag("knit" as String?)
                }
                Section("Delivery format") { choices(Self.formats, $filters.formats) }
                Section("Skill level") { choices(Self.skills, $filters.skills) }
                Button("Clear filters") { filters = Filters() }
            }.navigationTitle("Project filters")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Apply") { apply(filters); dismiss() }
                    .disabled([filters.userBustIn, filters.userHipIn].compactMap { $0 }.contains { $0 <= 0 }) }
            }
        }
    }
    private func measurement(_ label: String, value: Binding<Double?>) -> some View {
        HStack {
            Text(label)
            Spacer()
            TextField("Any", value: value, format: .number)
                .multilineTextAlignment(.trailing).keyboardType(.decimalPad).accessibilityLabel(label + " in inches")
        }
    }
    private func choices(_ options: [(String, String)], _ selection: Binding<[String]>) -> some View {
        ForEach(options, id: \.0) { option in
            Toggle(option.1, isOn: Binding(get: { selection.wrappedValue.contains(option.0) }, set: { enabled in
                selection.wrappedValue.removeAll { $0 == option.0 }
                if enabled { selection.wrappedValue.append(option.0) }
            }))
        }
    }
}
