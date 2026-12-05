import SwiftUI
import UIKit

enum LabDesign {
    static let sheetCornerRadius: CGFloat = 22
    static let cardCornerRadius: CGFloat = 14
    static let controlCornerRadius: CGFloat = 12
    static let controlHeight: CGFloat = 44
    static let spring = Animation.spring(response: 0.32, dampingFraction: 0.88)
    static let snappySpring = Animation.spring(response: 0.22, dampingFraction: 0.9)

    @MainActor
    static func dismissKeyboard() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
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
                .minimumScaleFactor(0.8)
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
            HStack(spacing: 7) {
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
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .foregroundStyle(isDisabled ? Color.secondary : Color.white)
            .frame(maxWidth: .infinity)
            .frame(minHeight: LabDesign.controlHeight)
            .padding(.horizontal, 12)
            .background(
                isDisabled ? Color(.tertiarySystemFill) : tint,
                in: RoundedRectangle(cornerRadius: LabDesign.controlCornerRadius, style: .continuous)
            )
            .contentShape(RoundedRectangle(cornerRadius: LabDesign.controlCornerRadius, style: .continuous))
        }
        .buttonStyle(.plain)
        .disabled(isDisabled)
        .accessibilityIdentifier(identifier)
    }
}

struct LabSecondaryActionButton: View {
    let title: String
    let systemImage: String
    var tint: Color = .primary
    var isDisabled: Bool = false
    let identifier: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                Image(systemName: systemImage)
                    .font(.subheadline.weight(.semibold))
                Text(title)
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .foregroundStyle(isDisabled ? Color.secondary : tint)
            .frame(maxWidth: .infinity)
            .frame(minHeight: LabDesign.controlHeight)
            .padding(.horizontal, 12)
            .background(
                Color(.tertiarySystemFill),
                in: RoundedRectangle(cornerRadius: LabDesign.controlCornerRadius, style: .continuous)
            )
            .contentShape(RoundedRectangle(cornerRadius: LabDesign.controlCornerRadius, style: .continuous))
        }
        .buttonStyle(.plain)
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

enum LabDurationFormat {
    static func shortDuration(_ seconds: Double) -> String {
        let total = max(0, Int(seconds.rounded()))
        let hours = total / 3600
        let minutes = (total % 3600) / 60
        let secs = total % 60
        if hours > 0 { return "\(hours)h \(minutes)m" }
        if minutes > 0 { return secs > 0 ? "\(minutes)m \(secs)s" : "\(minutes)m" }
        return "\(secs)s"
    }

    static func etaClock(_ secondsFromNow: Double) -> String {
        let arrival = Date().addingTimeInterval(max(0, secondsFromNow))
        return arrival.formatted(date: .omitted, time: .shortened)
    }

    static func multiplier(_ rate: Double) -> String {
        if abs(rate - rate.rounded()) < 0.01 {
            return "\(Int(rate.rounded()))x"
        }
        if abs((rate * 10).rounded() - rate * 10) < 0.01 {
            return String(format: "%.1fx", rate)
        }
        return String(format: "%.2fx", rate)
    }
}

struct LabSpeedControl: View {
    @Binding var rate: Double
    let baseDurationSeconds: Double?
    let tint: Color
    let identifierPrefix: String

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                Text(LabDurationFormat.multiplier(rate))
                    .font(.caption.weight(.bold).monospacedDigit())
                    .foregroundStyle(tint)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(tint.opacity(0.14), in: Capsule())
                    .accessibilityIdentifier("\(identifierPrefix)-speed-value")

                Slider(value: $rate, in: 0.25...4.0, step: 0.25)
                    .tint(tint)
                    .accessibilityIdentifier("\(identifierPrefix)-speed-slider")

                if let baseDurationSeconds, baseDurationSeconds.isFinite, baseDurationSeconds > 0 {
                    let scaled = baseDurationSeconds / max(0.25, rate)
                    Text("ETA \(LabDurationFormat.shortDuration(scaled)) · \(LabDurationFormat.etaClock(scaled))")
                        .font(.caption2.weight(.medium).monospacedDigit())
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.75)
                        .accessibilityIdentifier("\(identifierPrefix)-eta")
                }
            }

            HStack(spacing: 5) {
                presetButton(0.5)
                presetButton(1.0)
                presetButton(2.0)
                presetButton(4.0)
            }
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 6)
        .background(Color(.tertiarySystemFill).opacity(0.55), in: RoundedRectangle(cornerRadius: LabDesign.controlCornerRadius, style: .continuous))
    }

    private func presetButton(_ preset: Double) -> some View {
        let isSelected = abs(rate - preset) < 0.01
        return Button {
            withAnimation(LabDesign.snappySpring) {
                rate = preset
            }
        } label: {
            Text(LabDurationFormat.multiplier(preset))
                .font(.caption2.weight(.semibold).monospacedDigit())
                .foregroundStyle(isSelected ? .white : .primary)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 4)
                .background(
                    isSelected ? tint : Color(.tertiarySystemFill),
                    in: RoundedRectangle(cornerRadius: 7, style: .continuous)
                )
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("\(identifierPrefix)-rate-\(LabDurationFormat.multiplier(preset))")
    }
}
