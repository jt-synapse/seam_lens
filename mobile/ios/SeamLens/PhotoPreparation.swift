import SwiftUI
import CoreTransferable
import ImageIO
import UniformTypeIdentifiers
import UIKit

enum PhotoPreparation {
    static let badImage = ServiceFailure(code: "INVALID_IMAGE", message: "Choose a photo with a visible dress or top.")
    private static func thumbnail(_ source: CGImageSource?) throws -> CGImage {
        guard let source else { throw badImage }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 2560,
            kCGImageSourceShouldCacheImmediately: true
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { throw badImage }
        return image
    }
    static func preview(_ data: Data) throws -> CGImage {
        try thumbnail(CGImageSourceCreateWithData(data as CFData, nil))
    }
    static func preview(file: URL) throws -> CGImage {
        try thumbnail(CGImageSourceCreateWithURL(file as CFURL, nil))
    }
    static func preview(camera: UIImage) throws -> CGImage {
        let aspect = min(1, 2560 / max(camera.size.width, camera.size.height))
        let size = CGSize(width: max(1, floor(camera.size.width * aspect)), height: max(1, floor(camera.size.height * aspect)))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let rendered = UIGraphicsImageRenderer(size: size, format: format).image { _ in
            camera.draw(in: CGRect(origin: .zero, size: size))
        }
        guard let image = rendered.cgImage else { throw badImage }
        return image
    }

    static func jpeg(_ image: CGImage, crop: CGRect) throws -> Data {
        let bounds = CGRect(x: 0, y: 0, width: image.width, height: image.height)
        let region = CGRect(x: crop.minX * bounds.width, y: crop.minY * bounds.height,
                            width: crop.width * bounds.width, height: crop.height * bounds.height).integral.intersection(bounds)
        guard !region.isEmpty, let cropped = image.cropping(to: region) else { throw badImage }
        let scale = min(1, 1280 / max(region.width, region.height))
        let width = max(1, Int(region.width * scale))
        let height = max(1, Int(region.height * scale))
        guard let ctx = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
                                  space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
        else { throw badImage }
        let rect = CGRect(x: 0, y: 0, width: width, height: height)
        ctx.setFillColor(CGColor(gray: 1, alpha: 1))
        ctx.fill(rect)
        ctx.interpolationQuality = .high
        ctx.draw(cropped, in: rect)
        guard let output = ctx.makeImage() else { throw badImage }
        let bytes = NSMutableData()
        guard let writer = CGImageDestinationCreateWithData(bytes, UTType.jpeg.identifier as CFString, 1, nil) else { throw badImage }
        CGImageDestinationAddImage(writer, output, [kCGImageDestinationLossyCompressionQuality: 0.82] as CFDictionary)
        guard CGImageDestinationFinalize(writer), bytes.length <= 4 * 1024 * 1024 else { throw badImage }
        return bytes as Data
    }
}

struct PickedGarment: Transferable {
    let image: CGImage
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { received in
            try PickedGarment(image: PhotoPreparation.preview(file: received.file))
        }
    }
}

struct CameraSheet: UIViewControllerRepresentable {
    let finish: (UIImage?) -> Void
    func makeCoordinator() -> Coordinator { Coordinator(finish) }
    func makeUIViewController(context: Context) -> UIImagePickerController {
        let controller = UIImagePickerController()
        controller.sourceType = .camera
        controller.delegate = context.coordinator
        return controller
    }
    func updateUIViewController(_ uiViewController: UIImagePickerController, context: Context) {}
    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let finish: (UIImage?) -> Void
        init(_ finish: @escaping (UIImage?) -> Void) { self.finish = finish }
        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { finish(nil) }
        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            finish(info[.originalImage] as? UIImage)
        }
    }
}

struct CropSheet: View {
    let image: CGImage
    let submit: (Data, Bool) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var top = 0.0
    @State private var bottom = 1.0
    @State private var left = 0.0
    @State private var right = 1.0
    @State private var error = ""
    private var crop: CGRect { CGRect(x: left, y: top, width: right - left, height: bottom - top) }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Image(decorative: image, scale: 1).resizable().aspectRatio(contentMode: .fit)
                        .overlay { GeometryReader { proxy in
                            let rect = CGRect(x: crop.minX * proxy.size.width, y: crop.minY * proxy.size.height,
                                              width: crop.width * proxy.size.width, height: crop.height * proxy.size.height)
                            Path { path in
                                path.addRect(CGRect(origin: .zero, size: proxy.size))
                                path.addRect(rect)
                            }.fill(.black.opacity(0.52), style: FillStyle(eoFill: true))
                            Path(rect).stroke(.white, lineWidth: 2)
                        } }.frame(maxHeight: 320)
                    Group {
                        cropSlider("Left edge", $left, 0...max(0.001, right - 0.1))
                        cropSlider("Right edge", $right, min(0.999, left + 0.1)...1)
                        cropSlider("Top edge", $top, 0...max(0.001, bottom - 0.1))
                        cropSlider("Bottom edge", $bottom, min(0.999, top + 0.1)...1)
                    }
                    Text("Search sends the selected area to SeamLens and Google Gemini for garment analysis.")
                    Button("Agree and search") {
                        do {
                            let jpeg = try PhotoPreparation.jpeg(image, crop: crop)
                            dismiss()
                            submit(jpeg, crop != CGRect(x: 0, y: 0, width: 1, height: 1))
                        } catch { self.error = error.localizedDescription }
                    }.buttonStyle(.borderedProminent)
                    if !error.isEmpty { Text(error) }
                }.padding()
            }
            .navigationTitle("Crop garment")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
    }
    func cropSlider(_ label: String, _ value: Binding<Double>, _ range: ClosedRange<Double>) -> some View {
        VStack(alignment: .leading) {
            Text(label).font(.caption)
            Slider(value: value, in: range).accessibilityLabel(label)
                .accessibilityValue("\(Int(value.wrappedValue * 100)) percent")
        }
    }
}
