import SwiftUI

enum LabDesign {
    static let sheetCornerRadius: CGFloat = 24
    static let cardCornerRadius: CGFloat = 14
    static let controlCornerRadius: CGFloat = 12
    static let spring = Animation.spring(response: 0.34, dampingFraction: 0.88)
    static let snappySpring = Animation.spring(response: 0.24, dampingFraction: 0.9)
}

struct LabFloatingCard<Content: View>: View {
    let cornerRadius: CGFloat
    @ViewBuilder let content: Content

    init(cornerRadius: CGFloat = LabDesign.sheetCornerRadius, @ViewBuilder content: () -> Content) {
        self.cornerRadius = cornerRadius
        self.content = content()
    }

    var body: some View {
        content
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(.primary.opacity(0.09), lineWidth: 0.75)
            )
            .shadow(color: .black.opacity(0.14), radius: 18, x: 0, y: 8)
    }
}

struct LabCoordinateInputRow: View {
    let latitudeLabel: String
    let longitudeLabel: String
    @Binding var latitude: String
    @Binding var longitude: String
    let latitudeID: String
    let longitudeID: String

    init(
        latitudeLabel: String = "Latitude",
        longitudeLabel: String = "Longitude",
        latitude: Binding<String>,
        longitude: Binding<String>,
        latitudeID: String,
        longitudeID: String
    ) {
        self.latitudeLabel = latitudeLabel
        self.longitudeLabel = longitudeLabel
        self._latitude = latitude
        self._longitude = longitude
        self.latitudeID = latitudeID
        self.longitudeID = longitudeID
    }

    var body: some View {
        HStack(spacing: 8) {
            LabLabeledField(
                tag: "LAT",
                placeholder: latitudeLabel,
                text: $latitude,
                identifier: latitudeID
            )
            LabLabeledField(
                tag: "LON",
                placeholder: longitudeLabel,
                text: $longitude,
                identifier: longitudeID
            )
        }
    }
}

struct LabLabeledField: View {
    let tag: String
    let placeholder: String
    @Binding var text: String
    let identifier: String
    var keyboardType: UIKeyboardType = .numbersAndPunctuation

    var body: some View {
        HStack(spacing: 6) {
            Text(tag)
                .font(.caption2.weight(.semibold))
                .foregroundStyle(.secondary)
                .fixedSize()
            TextField(placeholder, text: $text)
                .keyboardType(keyboardType)
                .font(.subheadline.monospacedDigit())
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .accessibilityIdentifier(identifier)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 9)
        .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: LabDesign.controlCornerRadius, style: .continuous))
    }
}

struct LabStatusPill: View {
    let text: String
    let systemImage: String
    let tint: Color
    var identifier: String? = nil

    var body: some View {
        HStack(spacing: 5) {
            Image(systemName: systemImage)
                .font(.caption2.weight(.semibold))
                .foregroundStyle(tint)
            Text(text)
                .font(.caption.weight(.medium))
                .foregroundStyle(.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
                .modifier(OptionalAccessibilityID(identifier: identifier))
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .background(.ultraThinMaterial, in: Capsule())
        .overlay(
            Capsule()
                .strokeBorder(.primary.opacity(0.08), lineWidth: 0.75)
        )
        .shadow(color: .black.opacity(0.08), radius: 6, x: 0, y: 2)
    }
}

struct LabMetricTile: View {
    let label: String
    let value: String
    var valueID: String? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label)
                .font(.caption2.weight(.medium))
                .foregroundStyle(.secondary)
            Text(value)
                .font(.subheadline.weight(.semibold).monospacedDigit())
                .foregroundStyle(.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .modifier(OptionalAccessibilityID(identifier: valueID))
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
    }
}

struct LabPrimaryActionButton: View {
    let title: String
    let systemImage: String
    let tint: Color
    let isLoading: Bool
    let isDisabled: Bool
    let identifier: String
    let action: () -> Void

    init(
        title: String,
        systemImage: String,
        tint: Color = .blue,
        isLoading: Bool = false,
        isDisabled: Bool = false,
        identifier: String,
        action: @escaping () -> Void
    ) {
        self.title = title
        self.systemImage = systemImage
        self.tint = tint
        self.isLoading = isLoading
        self.isDisabled = isDisabled
        self.identifier = identifier
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                if isLoading {
                    ProgressView()
                        .tint(.white)
                        .controlSize(.small)
                } else {
                    Image(systemName: systemImage)
                        .font(.subheadline.weight(.semibold))
                }
                Text(title)
                    .font(.subheadline.weight(.semibold))
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 10)
        }
        .buttonStyle(.borderedProminent)
        .buttonBorderShape(.roundedRectangle(radius: 14))
        .tint(tint)
        .disabled(isDisabled)
        .accessibilityIdentifier(identifier)
    }
}

struct OptionalAccessibilityID: ViewModifier {
    let identifier: String?

    @ViewBuilder
    func body(content: Content) -> some View {
        if let identifier {
            content.accessibilityIdentifier(identifier)
        } else {
            content
        }
    }
}
