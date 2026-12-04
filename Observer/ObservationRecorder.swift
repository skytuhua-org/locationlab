import Foundation
import LocationContracts

struct ObservationSample: Equatable, Sendable {
    let sequence: UInt64
    let wallTimestamp: Date
    let arrivalNanoseconds: UInt64
    let coordinate: Coordinate
    let horizontalAccuracy: Double?
    let verticalAccuracy: Double?
    let altitude: Double?
    let speed: Double?
    let course: Double?
    let simulatedBySoftware: Bool?
    let producedByAccessory: Bool?
}

struct ObservationStatistics: Equatable, Sendable {
    let count: Int
    let medianIntervalSeconds: Double?
    let p95IntervalSeconds: Double?
    let maximumGapSeconds: Double?
    let invalidHorizontalAccuracyCount: Int
    let invalidSpeedCount: Int
    let simulatedCount: Int
    let accessoryCount: Int
}

/// Bounded local observation recorder. It never writes to any injection service and
/// deliberately exposes aggregate statistics rather than raw traces for evidence.
actor ObservationRecorder {
    private let capacity: Int
    private var samples: [ObservationSample] = []
    private var nextSequence: UInt64 = 0

    init(capacity: Int = 10_000) {
        self.capacity = max(1, capacity)
    }

    func record(coordinate: Coordinate,
                wallTimestamp: Date,
                arrivalNanoseconds: UInt64,
                horizontalAccuracy: Double?,
                verticalAccuracy: Double?,
                altitude: Double?,
                speed: Double?,
                course: Double?,
                simulatedBySoftware: Bool?,
                producedByAccessory: Bool?) -> ObservationSample {
        let sample = ObservationSample(
            sequence: nextSequence,
            wallTimestamp: wallTimestamp,
            arrivalNanoseconds: arrivalNanoseconds,
            coordinate: coordinate,
            horizontalAccuracy: horizontalAccuracy,
            verticalAccuracy: verticalAccuracy,
            altitude: altitude,
            speed: speed,
            course: course,
            simulatedBySoftware: simulatedBySoftware,
            producedByAccessory: producedByAccessory
        )
        nextSequence += 1
        samples.append(sample)
        if samples.count > capacity { samples.removeFirst(samples.count - capacity) }
        return sample
    }

    func stop() {}

    func clear() {
        samples.removeAll()
        nextSequence = 0
    }

    func count() -> Int { samples.count }

    func statistics() -> ObservationStatistics {
        let intervals = zip(samples, samples.dropFirst()).compactMap { previous, current -> Double? in
            guard current.arrivalNanoseconds >= previous.arrivalNanoseconds else { return nil }
            return Double(current.arrivalNanoseconds - previous.arrivalNanoseconds) / 1_000_000_000
        }.sorted()
        return ObservationStatistics(
            count: samples.count,
            medianIntervalSeconds: percentile(intervals, 0.5),
            p95IntervalSeconds: percentile(intervals, 0.95),
            maximumGapSeconds: intervals.max(),
            invalidHorizontalAccuracyCount: samples.filter { $0.horizontalAccuracy == nil }.count,
            invalidSpeedCount: samples.filter { $0.speed == nil }.count,
            simulatedCount: samples.filter { $0.simulatedBySoftware == true }.count,
            accessoryCount: samples.filter { $0.producedByAccessory == true }.count
        )
    }

    func aggregateDeviationMeters(planned: [Coordinate]) -> Double? {
        guard !planned.isEmpty, !samples.isEmpty else { return nil }
        let values = samples.prefix(planned.count).enumerated().map { index, sample in
            sample.coordinate.distance(to: planned[index])
        }
        return values.reduce(0, +) / Double(values.count)
    }

    private func percentile(_ sorted: [Double], _ fraction: Double) -> Double? {
        guard !sorted.isEmpty else { return nil }
        let index = min(sorted.count - 1, max(0, Int((Double(sorted.count - 1) * fraction).rounded())))
        return sorted[index]
    }
}
