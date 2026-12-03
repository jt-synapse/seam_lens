import SwiftUI
import PhotosUI
import AVFoundation

@main
struct SeamLensApp: App {
    @StateObject private var discovery = Discovery()
    var body: some Scene { WindowGroup { HomeView(model: discovery).tint(.accentColor) } }
}

struct CatalogImage: View {
    let url: URL?
    let label: String
    var body: some View {
        Group {
            if let url, url.isFileURL, let image = UIImage(contentsOfFile: url.path) {
                Image(uiImage: image).resizable().scaledToFit()
            } else if let url, !url.isFileURL {
                AsyncImage(url: url) { phase in
                    switch phase {
                    case .success(let image): image.resizable().scaledToFit()
                    case .empty: ProgressView()
                    default: Image(systemName: "photo")
                    }
                }
            } else { Image(systemName: "photo") }
        }.accessibilityLabel(label)
    }
}

private struct DraftPhoto: Identifiable {
    let id = UUID()
    let image: CGImage
}

struct HomeView: View {
    @ObservedObject var model: Discovery
    @State private var picker: PhotosPickerItem?
    @State private var draft: DraftPhoto?
    @State private var showCamera = false
    @State private var cameraDraft: DraftPhoto?
    @State private var fetchingPhoto = false
    @State private var link = ""
    @State private var confirmLink = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    Text("From a photo to a pattern.").font(.system(.largeTitle, design: .serif)).bold()
                    Text("Find dress and top patterns with the cut, neckline and sleeves you love.")
                    if model.api.fixture {
                        Label("Offline sample catalog", systemImage: "square.stack.3d.up")
                            .font(.subheadline).foregroundStyle(.secondary)
                    } else { photoInputs }
                    if model.loading {
                        HStack { ProgressView("Finding patterns"); Spacer(); Button("Cancel", action: model.cancelRequest) }
                    }
                    Text("Sample silhouettes").font(.title2).bold().accessibilityAddTraits(.isHeader)
                    ForEach(model.samples) { sample in
                        Button {
                            model.search(.sample(sample.slug), focus: sample.defaultFocusRegion)
                        } label: {
                            VStack(alignment: .leading, spacing: 8) {
                                CatalogImage(url: model.api.assetURL(sample.imageUrl), label: sample.title)
                                    .frame(maxWidth: .infinity).frame(height: 180)
                                Text(sample.title).font(.title3).bold()
                                Text(sample.caption).font(.subheadline)
                            }.frame(maxWidth: .infinity, alignment: .leading)
                        }.buttonStyle(.plain).accessibilityIdentifier("sample-" + sample.slug)
                    }
                    if model.samples.isEmpty {
                        Text("No samples to display.").foregroundStyle(.secondary)
                        Button("Reload samples") { Task { await model.gallery() } }
                    }
                }.padding()
            }
            .navigationTitle("SeamLens")
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(isPresented: $model.showingResults) { ResultsView(model: model) }
            .onChange(of: model.showingResults) { _, visible in if !visible { model.closeResults() } }
            .refreshable { await model.gallery() }
            .task { await model.gallery() }
            .task(id: picker) {
                guard let selection = picker else { return }
                fetchingPhoto = true
                defer { if picker == selection { fetchingPhoto = false; picker = nil } }
                do {
                    guard let picked = try await selection.loadTransferable(type: PickedGarment.self) else { throw PhotoPreparation.badImage }
                    try Task.checkCancellation()
                    draft = DraftPhoto(image: picked.image)
                } catch { if !Task.isCancelled { model.message = error.localizedDescription } }
            }
            .sheet(isPresented: $showCamera, onDismiss: { draft = cameraDraft; cameraDraft = nil }) {
                CameraSheet { image in
                    if let image {
                        do { cameraDraft = try DraftPhoto(image: PhotoPreparation.preview(camera: image)) }
                        catch { model.message = error.localizedDescription }
                    }
                    showCamera = false
                }.ignoresSafeArea()
            }
            .sheet(item: $draft) { photo in
                CropSheet(image: photo.image) { bytes, cropped in model.search(.photo(bytes, cropped: cropped)) }
            }
            .alert("Search this image?", isPresented: $confirmLink) {
                Button("Cancel", role: .cancel) {}
                Button("Agree and search") { model.search(.link(link.trimmingCharacters(in: .whitespacesAndNewlines))) }
            } message: { Text("SeamLens fetches the image and sends it to Google Gemini for garment analysis.") }
            .alert("Search update", isPresented: Binding(get: { model.message != nil }, set: { if !$0 { model.message = nil } })) {
                Button("OK") { model.message = nil }
            } message: { Text(model.message ?? "") }
        }
    }

    @ViewBuilder private var photoInputs: some View {
        PhotosPicker(selection: $picker, matching: .images) {
            Label("Choose a photo", systemImage: "photo").frame(maxWidth: .infinity)
        }.buttonStyle(.borderedProminent).disabled(fetchingPhoto)
        if fetchingPhoto { ProgressView("Preparing photo") }
        Button { Task { await openCamera() } } label: { Label("Take a photo", systemImage: "camera") }
            .buttonStyle(.bordered)
        DisclosureGroup("Use an image link") {
            TextField("https://", text: $link).textInputAutocapitalization(.never).keyboardType(.URL)
                .autocorrectionDisabled().textFieldStyle(.roundedBorder).accessibilityLabel("Direct image URL")
            Button("Search image link") {
                guard SearchAPI.directImageLink(link) != nil else {
                    model.message = "Enter a public HTTPS image address without a username or password."
                    return
                }
                confirmLink = true
            }.buttonStyle(.bordered)
        }
    }
    @MainActor private func openCamera() async {
        guard UIImagePickerController.isSourceTypeAvailable(.camera) else {
            model.message = "The camera is unavailable. Choose a photo or a sample silhouette."
            return
        }
        let allowed: Bool
        if AVCaptureDevice.authorizationStatus(for: .video) == .notDetermined {
            allowed = await AVCaptureDevice.requestAccess(for: .video)
        } else { allowed = AVCaptureDevice.authorizationStatus(for: .video) == .authorized }
        if allowed { showCamera = true } else { model.message = "Allow camera access in Settings, choose a photo, or try a sample." }
    }
}

struct ResultsView: View {
    @ObservedObject var model: Discovery
    @State private var showFilters = false
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Menu {
                    ForEach(model.available, id: \.self) { region in
                        Button(region.label) { model.refine(focus: region, filters: model.filters) }
                    }
                } label: { Label(model.focus.label, systemImage: "scope") }
                .accessibilityIdentifier("focus").buttonStyle(.bordered)
                Button("Project filters") { showFilters = true }.buttonStyle(.bordered)
                if model.loading { ProgressView("Updating matches") }
                if let result = model.result {
                    if result.queryStatus == "unsupported_category_v1" { Text("Whole-garment search supports dresses and tops. Try an upper-body focus.") }
                    if result.queryStatus == "low_visibility_partial" { Text("Some garment details are hard to see.") }
                    ForEach(result.warnings, id: \.self) { Text($0.replacingOccurrences(of: "_", with: " ").capitalized).font(.subheadline) }
                    if result.results.isEmpty {
                        Text("No matching patterns").font(.headline)
                        ForEach(result.relaxationHints, id: \.facet) { hint in
                            Button(hint.label) {
                                var changed = model.filters
                                changed.clear(hint.facet)
                                model.refine(focus: model.focus, filters: changed)
                            }
                        }
                    }
                    ForEach(Array(result.results.enumerated()), id: \.element.id) { index, card in
                        PatternView(card: card, rank: index + 1, session: result.querySessionId, focus: model.appliedFocus, api: model.api)
                        Divider()
                    }
                }
            }.frame(maxWidth: .infinity, alignment: .leading).padding()
        }.navigationTitle("Pattern matches")
        .sheet(isPresented: $showFilters) { FilterSheet(filters: model.filters) { model.refine(focus: model.focus, filters: $0) } }
    }
}

struct PatternView: View {
    let card: PatternCard
    let rank: Int
    let session: String
    let focus: Focus
    let api: SearchAPI
    @State private var selected = "Cover"
    @State private var demoLink = false
    @Environment(\.openURL) private var open
    var images: [(String, String)] {
        var choices = [("Cover", card.coverImageUrl)]
        if let front = card.flatFrontImageUrl { choices.append(("Front flat", front)) }
        if let back = card.flatBackImageUrl { choices.append(("Back flat", back)) }
        return choices
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(card.makerName).font(.subheadline).foregroundStyle(.secondary)
            Text(card.title).font(.system(.title2, design: .serif)).accessibilityAddTraits(.isHeader)
            Text(card.viewLabel).font(.subheadline)
            let image = images.first { $0.0 == selected } ?? images[0]
            CatalogImage(url: api.assetURL(image.1), label: card.title + " " + image.0).frame(maxWidth: .infinity).frame(height: 190)
            if images.count > 1 {
                Picker("Pattern image", selection: $selected) {
                    ForEach(images, id: \.0) { Text($0.0).tag($0.0) }
                }.pickerStyle(.segmented)
            }
            Text("Sizes " + card.designerSizeLabel)
            if let bust = measurementRange(card.bustRangeIn) { Text("Bust " + bust) }
            if let hip = measurementRange(card.hipRangeIn) { Text("Hip " + hip) }
            Text([card.substrateType.capitalized, formatLabel(card.skillLevel, FilterSheet.skills)]
                .joined(separator: " · ")).font(.subheadline)
            Text(card.formats.map { formatLabel($0, FilterSheet.formats) }.joined(separator: " · ")).font(.subheadline)
            if let price = card.priceCents {
                Text((Double(price) / 100).formatted(.currency(code: card.currency)))
            }
            ForEach(card.matchedChips.indices, id: \.self) { i in Label(card.matchedChips[i].label, systemImage: "checkmark.circle").accessibilityLabel("Match: " + card.matchedChips[i].label) }
            ForEach(card.diffChips.indices, id: \.self) { i in Label(card.diffChips[i].label, systemImage: "arrow.left.and.right").accessibilityLabel("Difference: " + card.diffChips[i].label) }
            Button("View maker listing") {
                if api.fixture { demoLink = true }
                else if let url = api.makerURL(card, session: session, focus: focus, rank: rank) { open(url) }
            }.accessibilityIdentifier("maker-\(rank)").buttonStyle(.borderedProminent)
            .alert("Demo maker link", isPresented: $demoLink) { Button("Done") {} } message: {
                Text(card.makerName + " · " + card.title + " · " + card.designerSizeLabel)
            }
        }
    }
    private func measurementRange(_ values: [Double?]) -> String? {
        guard values.count == 2, let low = values[0], let high = values[1] else { return nil }
        return low.formatted() + "–" + high.formatted() + " in"
    }
    private func formatLabel(_ value: String, _ options: [(String, String)]) -> String {
        options.first { $0.0 == value }?.1 ?? value.replacingOccurrences(of: "_", with: " ").capitalized
    }

}
