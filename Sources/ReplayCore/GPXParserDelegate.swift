import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif
import LocationContracts

struct GPXParserLimits: Sendable {
    var maximumPointCount: Int
    var maximumXMLDepth: Int
    var maximumCapturedTextBytes: Int
    var maximumDiagnosticCount: Int
    var maximumTrackCount: Int = 1_024
    var maximumSegmentCount: Int = 4_096

    static let `default` = GPXParserLimits(
        maximumPointCount: GPXImporter.maximumPointCount,
        maximumXMLDepth: GPXImporter.maximumXMLDepth,
        maximumCapturedTextBytes: GPXImporter.maximumCapturedTextBytes,
        maximumDiagnosticCount: GPXImporter.maximumDiagnosticCount
    )
}

/// Internal single-pass XMLParser state machine. It is not thread-confined because
/// one instance is owned by one synchronous parse operation.
final class GPXParserDelegate: NSObject, XMLParserDelegate {
    private struct ElementFrame {
        let localName: String
        let namespaceURI: String?
        let isGPX: Bool
        let ignored: Bool
    }

    private struct TrackBuilder {
        var name: String?
        let kind: GPXTrackKind
        var segments: [GPXSegment] = []
        var routePoints: [GPXPoint] = []
        var sawName = false
    }

    private struct PointBuilder {
        enum Kind {
            case trackPoint, routePoint, waypoint
        }

        let kind: Kind
        let coordinate: Coordinate
        var timestamp: Date?
        var elevationMeters: Double?
        var sawTime = false
        var sawElevation = false
    }

    private enum CaptureKind {
        case trackName, time, elevation
    }

    private struct Capture {
        let kind: CaptureKind
        let elementName: String
        var text = ""
        var utf8Count = 0
    }

    private let limits: GPXParserLimits
    private let timestampFormatter: ISO8601DateFormatter
    private let fractionalTimestampFormatter: ISO8601DateFormatter

    private var elementStack: [ElementFrame] = []
    private var rootSeen = false
    private var rootClosed = false
    private var rootNamespace: String?
    private var rootVersion: String?
    private var currentTrack: TrackBuilder?
    private var currentSegmentPoints: [GPXPoint]?
    private var currentPoint: PointBuilder?
    private var capture: Capture?
    private var pointCount = 0
    private var trackCount = 0
    private var segmentCount = 0

    private(set) var tracks: [GPXTrack] = []
    private(set) var waypoints: [GPXPoint] = []
    private(set) var fatalReplayError: ReplayError?
    private(set) var xmlParserFailed = false

    init(limits: GPXParserLimits) {
        self.limits = limits
        self.timestampFormatter = ISO8601DateFormatter()
        self.timestampFormatter.formatOptions = [.withInternetDateTime]
        self.fractionalTimestampFormatter = ISO8601DateFormatter()
        self.fractionalTimestampFormatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    }

    func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        guard fatalReplayError == nil else { return }
        if Task.isCancelled {
            fail(.cancelled, parser: parser)
            return
        }

        let depth = elementStack.count + 1
        guard depth <= limits.maximumXMLDepth else {
            fail(.resourceLimit, parser: parser)
            return
        }

        let parent = elementStack.last
        let normalizedNamespace = namespaceURI?.isEmpty == false ? namespaceURI : nil
        let isRoot = elementStack.isEmpty
        if isRoot {
            guard validateRoot(elementName, namespaceURI: normalizedNamespace, attributes: attributeDict) else {
                fail(.invalidStructure, parser: parser)
                return
            }
        }

        let isGPX = isRoot || (normalizedNamespace == rootNamespace)
        let ignored = (parent?.ignored ?? false) || !isGPX || elementName == "extensions"
        let frame = ElementFrame(
            localName: elementName,
            namespaceURI: normalizedNamespace,
            isGPX: isGPX,
            ignored: ignored
        )
        elementStack.append(frame)

        if capture != nil {
            fail(.invalidStructure, parser: parser)
            return
        }
        guard !ignored, isGPX, !isRoot else { return }

        switch elementName {
        case "trk":
            guard parent?.localName == "gpx", parent?.isGPX == true, currentTrack == nil else {
                fail(.invalidStructure, parser: parser)
                return
            }
            guard reserveTrack(parser) else { return }
            currentTrack = TrackBuilder(kind: .track)
        case "rte":
            guard parent?.localName == "gpx", parent?.isGPX == true, currentTrack == nil else {
                fail(.invalidStructure, parser: parser)
                return
            }
            guard reserveTrack(parser), reserveSegment(parser) else { return }
            currentTrack = TrackBuilder(kind: .route)
        case "wpt":
            guard parent?.localName == "gpx", parent?.isGPX == true, currentPoint == nil else {
                fail(.invalidStructure, parser: parser)
                return
            }
            startPoint(kind: .waypoint, attributes: attributeDict, parser: parser)
        case "trkseg":
            guard parent?.localName == "trk", parent?.isGPX == true,
                  currentTrack?.kind == .track, currentSegmentPoints == nil else {
                fail(.invalidStructure, parser: parser)
                return
            }
            guard reserveSegment(parser) else { return }
            currentSegmentPoints = []
        case "trkpt":
            guard parent?.localName == "trkseg", parent?.isGPX == true,
                  currentSegmentPoints != nil, currentPoint == nil else {
                fail(.invalidStructure, parser: parser)
                return
            }
            startPoint(kind: .trackPoint, attributes: attributeDict, parser: parser)
        case "rtept":
            guard parent?.localName == "rte", parent?.isGPX == true,
                  currentTrack?.kind == .route, currentPoint == nil else {
                fail(.invalidStructure, parser: parser)
                return
            }
            startPoint(kind: .routePoint, attributes: attributeDict, parser: parser)
        case "name":
            guard parent?.localName == "trk" || parent?.localName == "rte", parent?.isGPX == true,
                  currentTrack != nil else {
                return
            }
            guard currentTrack?.sawName == false else {
                fail(.invalidStructure, parser: parser)
                return
            }
            currentTrack?.sawName = true
            capture = Capture(kind: .trackName, elementName: elementName)
        case "time", "ele":
            guard isPointElement(parent?.localName), parent?.isGPX == true, currentPoint != nil else {
                return
            }
            if elementName == "time" {
                guard currentPoint?.sawTime == false else {
                    fail(.invalidStructure, parser: parser)
                    return
                }
                currentPoint?.sawTime = true
                capture = Capture(kind: .time, elementName: elementName)
            } else {
                guard currentPoint?.sawElevation == false else {
                    fail(.invalidStructure, parser: parser)
                    return
                }
                currentPoint?.sawElevation = true
                capture = Capture(kind: .elevation, elementName: elementName)
            }
        default:
            return
        }
    }

    func parser(_ parser: XMLParser, foundCDATA CDATABlock: Data) {
        guard capture != nil else { return }
        guard let text = String(data: CDATABlock, encoding: .utf8) else {
            fail(.unsupportedEncoding, parser: parser)
            return
        }
        self.parser(parser, foundCharacters: text)
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        guard fatalReplayError == nil, var active = capture else { return }
        active.text += string
        active.utf8Count += string.utf8.count
        guard active.utf8Count <= limits.maximumCapturedTextBytes else {
            fail(.resourceLimit, parser: parser)
            return
        }
        capture = active
    }

    func parser(
        _ parser: XMLParser,
        didEndElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?
    ) {
        guard fatalReplayError == nil else { return }
        if Task.isCancelled {
            fail(.cancelled, parser: parser)
            return
        }
        guard let frame = elementStack.last, frame.localName == elementName else {
            fail(.malformedXML, parser: parser)
            return
        }

        if var active = capture, active.elementName == elementName {
            let text = active.text.trimmingCharacters(in: .whitespacesAndNewlines)
            do {
                try finishCapture(active.kind, text: text)
            } catch let error as ReplayError {
                fail(error, parser: parser)
                return
            } catch {
                fail(.invalidStructure, parser: parser)
                return
            }
            active.text.removeAll(keepingCapacity: false)
            capture = nil
        }

        if !frame.ignored, frame.isGPX {
            switch elementName {
            case "trkpt", "rtept", "wpt":
                finishPoint()
            case "trkseg":
                if let points = currentSegmentPoints {
                    currentTrack?.segments.append(GPXSegment(points: points))
                }
                currentSegmentPoints = nil
            case "trk", "rte":
                finishTrack(kind: elementName == "trk" ? .track : .route)
            case "gpx":
                rootClosed = true
            default:
                break
            }
        }
        elementStack.removeLast()
    }

    func parser(_ parser: XMLParser, parseErrorOccurred parseError: Error) {
        xmlParserFailed = true
    }

    func parser(
        _ parser: XMLParser,
        resolveExternalEntityName name: String,
        systemID: String?
    ) -> Data? {
        nil
    }

    func makeDocument(originalSHA256: String) throws -> GPXDocument {
        if let fatalReplayError { throw fatalReplayError }
        guard rootSeen, rootClosed, elementStack.isEmpty,
              currentTrack == nil, currentSegmentPoints == nil,
              currentPoint == nil, capture == nil else {
            throw ReplayError.invalidStructure
        }
        return GPXDocument(
            tracks: tracks,
            waypoints: waypoints,
            diagnostics: [],
            originalSHA256: originalSHA256
        )
    }

    private func validateRoot(_ elementName: String, namespaceURI: String?, attributes: [String: String]) -> Bool {
        guard elementName == "gpx", !rootSeen else { return false }
        guard let version = attributes["version"], version == "1.0" || version == "1.1" else { return false }
        switch namespaceURI {
        case nil:
            break
        case "http://www.topografix.com/GPX/1/1":
            guard version == "1.1" else { return false }
        case "http://www.topografix.com/GPX/1/0":
            guard version == "1.0" else { return false }
        default:
            return false
        }
        rootSeen = true
        rootNamespace = namespaceURI
        rootVersion = version
        return true
    }

    private func reserveTrack(_ parser: XMLParser) -> Bool {
        guard trackCount < limits.maximumTrackCount else {
            fail(.resourceLimit, parser: parser)
            return false
        }
        trackCount += 1
        return true
    }

    private func reserveSegment(_ parser: XMLParser) -> Bool {
        guard segmentCount < limits.maximumSegmentCount else {
            fail(.resourceLimit, parser: parser)
            return false
        }
        segmentCount += 1
        return true
    }

    private func startPoint(kind: PointBuilder.Kind, attributes: [String: String], parser: XMLParser) {
        pointCount += 1
        guard pointCount <= limits.maximumPointCount else {
            fail(.resourceLimit, parser: parser)
            return
        }
        guard let latitudeText = attributes["lat"]?.trimmingCharacters(in: .whitespacesAndNewlines),
              let longitudeText = attributes["lon"]?.trimmingCharacters(in: .whitespacesAndNewlines),
              let latitude = Double(latitudeText), let longitude = Double(longitudeText),
              let coordinate = try? Coordinate(latitude: latitude, longitude: longitude) else {
            fail(.invalidPoint, parser: parser)
            return
        }
        currentPoint = PointBuilder(kind: kind, coordinate: coordinate)
    }

    private func finishCapture(_ kind: CaptureKind, text: String) throws {
        switch kind {
        case .trackName:
            currentTrack?.name = text.isEmpty ? nil : text
        case .time:
            guard let timestamp = timestampFormatter.date(from: text)
                ?? fractionalTimestampFormatter.date(from: text) else {
                throw ReplayError.invalidTimestamp
            }
            currentPoint?.timestamp = timestamp
        case .elevation:
            guard let elevation = Double(text) else {
                if currentPoint?.kind == .waypoint { throw ReplayError.invalidPoint }
                currentPoint?.elevationMeters = .nan
                return
            }
            if !elevation.isFinite, currentPoint?.kind == .waypoint {
                throw ReplayError.invalidPoint
            }
            currentPoint?.elevationMeters = elevation
        }
    }

    private func finishPoint() {
        guard let point = currentPoint else { return }
        let gpxPoint = GPXPoint(
            coordinate: point.coordinate,
            timestamp: point.timestamp,
            elevationMeters: point.elevationMeters
        )
        switch point.kind {
        case .trackPoint:
            currentSegmentPoints?.append(gpxPoint)
        case .routePoint:
            currentTrack?.routePoints.append(gpxPoint)
        case .waypoint:
            waypoints.append(gpxPoint)
        }
        currentPoint = nil
    }

    private func finishTrack(kind: GPXTrackKind) {
        guard var track = currentTrack, track.kind == kind else { return }
        if kind == .route {
            track.segments = [GPXSegment(points: track.routePoints)]
        }
        tracks.append(GPXTrack(name: track.name, kind: track.kind, segments: track.segments))
        currentTrack = nil
    }

    private func isPointElement(_ name: String?) -> Bool {
        name == "trkpt" || name == "rtept" || name == "wpt"
    }

    private func fail(_ error: ReplayError, parser: XMLParser) {
        guard fatalReplayError == nil else { return }
        fatalReplayError = error
        parser.abortParsing()
    }
}
