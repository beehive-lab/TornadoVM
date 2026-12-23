/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

// libtornado-coreai: a C interface to Apple Core AI, which only has a Swift one, for the
// java.lang.foreign bindings of tornado-coreai (CoreAINativeLib). Functions that can fail return an
// error message to release with tornado_coreai_free, or NULL. They may be called from any thread.

import CoreAI
import Foundation
import Metal

/// The kind of a model's feature, in the order in which a task passes them.
private enum Role: String {
    case input, state, output
}

private struct Feature {
    let role: Role
    let name: String
    let type: NDArray.ScalarType
    let shape: [Int]
    let byteCount: Int
}

private struct BridgeError: Error, CustomStringConvertible {
    let description: String
    init(_ description: String) { self.description = description }
}

private final class Model {
    /// Held while a run is encoded. Runs of one loaded model that several threads encode at once give wrong
    /// results on the GPU and the Neural Engine, without an error, also when each thread has its own
    /// function of the model (macOS 27.2). Models loaded separately do not disturb each other.
    private let encoding = NSLock()

    let function: InferenceFunction
    let features: [Feature]

    init(function: InferenceFunction) throws {
        self.function = function
        let d = function.descriptor
        features = try d.inputNames.map { try Model.feature(.input, $0, d.inputDescriptor(of: $0)) }
            + d.stateNames.map { try Model.feature(.state, $0, d.stateDescriptor(of: $0)) }
            + d.outputNames.map { try Model.feature(.output, $0, d.outputDescriptor(of: $0)) }
    }

    private static func feature(_ role: Role, _ name: String, _ descriptor: InferenceValue.Descriptor?) throws -> Feature {
        guard case .ndArray(let array)? = descriptor else {
            throw BridgeError("its \(role.rawValue) \(name) is not an array")
        }
        if array.hasDynamicShape {
            throw BridgeError("its \(role.rawValue) \(name) has a dynamic shape: export the model with fixed shapes")
        }
        guard let size = byteSize(array.scalarType) else {
            throw BridgeError("its \(role.rawValue) \(name) has elements of type \(array.scalarType), which no TornadoVM array holds")
        }
        return Feature(role: role, name: name, type: array.scalarType, shape: array.shape, byteCount: array.shape.reduce(size, *))
    }

    private static func byteSize(_ type: NDArray.ScalarType) -> Int? {
        switch type {
        case .bool, .int8, .uint8: return 1
        case .float16, .int16: return 2
        case .float32, .int32: return 4
        case .float64, .int64: return 8
        default: return nil
        }
    }

    /// Encodes one run of the function on a stream: one buffer and byte offset for every feature.
    func encode(_ buffers: [any MTLBuffer], _ offsets: [Int], to stream: ComputeStream) throws {
        var inputs: [String: InferenceFunction.AsyncValue] = [:]
        for (i, f) in features.enumerated() where f.role == .input {
            inputs[f.name] = InferenceFunction.AsyncValue(unsafeBuffer: buffers[i], byteOffset: offsets[i], scalarType: f.type, shape: f.shape)
        }
        try bind(0, buffers, offsets, inputs, InferenceFunction.AsyncMutableViews(), InferenceFunction.AsyncMutableViews(), stream)
    }

    /// Adds the states and outputs from feature `i` on to their views, then encodes. Recursive, since
    /// a view may only be used in the scope of the value it was made from.
    private func bind(_ i: Int, _ buffers: [any MTLBuffer], _ offsets: [Int], _ inputs: [String: InferenceFunction.AsyncValue],
                      _ states: consuming InferenceFunction.AsyncMutableViews, _ outputs: consuming InferenceFunction.AsyncMutableViews,
                      _ stream: ComputeStream) throws {
        if i == features.count {
            encoding.lock()
            defer { encoding.unlock() }
            _ = try function.encode(inputs: inputs, states: states, outputViews: outputs, to: stream)
            return
        }
        let f = features[i]
        if f.role == .input {
            try bind(i + 1, buffers, offsets, inputs, states, outputs, stream)
            return
        }
        var value = InferenceFunction.AsyncMutableValue(unsafeBuffer: buffers[i], byteOffset: offsets[i], scalarType: f.type, shape: f.shape)
        if f.role == .state {
            states.insert(&value, for: f.name)
            try bind(i + 1, buffers, offsets, inputs, states, outputs, stream)
        } else {
            outputs.insert(&value, for: f.name)
            try bind(i + 1, buffers, offsets, inputs, states, outputs, stream)
        }
    }
}

private final class Box<T>: @unchecked Sendable {
    var result: Result<T, Error>?
}

/// Runs asynchronous work from a caller that is not Swift, and blocks until it is done.
private func blocking<T>(_ work: @escaping @Sendable () async throws -> T) throws -> T {
    let box = Box<T>()
    let done = DispatchSemaphore(value: 0)
    Task.detached(priority: .userInitiated) {
        do { box.result = .success(try await work()) } catch { box.result = .failure(error) }
        done.signal()
    }
    done.wait()
    return try box.result!.get()
}

private final class StreamBox: @unchecked Sendable {
    let stream: ComputeStream
    private let queue: any MTLCommandQueue

    init(_ queue: any MTLCommandQueue) {
        self.queue = queue
        stream = ComputeStream(commandQueue: queue)
    }

    /// Waits for everything committed on the command queue, by Core AI or not.
    func drain() {
        guard let marker = queue.makeCommandBuffer() else { return }
        marker.commit()
        marker.waitUntilCompleted()
    }

    func wait() {
        try! blocking { await self.stream.currentWorkCompleted() }
    }
}

private func object<T: AnyObject>(_ pointer: UnsafeMutableRawPointer, _: T.Type) -> T {
    Unmanaged<T>.fromOpaque(pointer).takeUnretainedValue()
}

private func metal<T>(_ pointer: UnsafeMutableRawPointer, _: T.Type) -> T {
    Unmanaged<AnyObject>.fromOpaque(pointer).takeUnretainedValue() as! T
}

private func message(_ error: Error) -> UnsafeMutablePointer<CChar>? {
    strdup((error as? BridgeError)?.description ?? String(describing: error))
}

/// Releases a string this library returned.
@_cdecl("tornado_coreai_free")
public func tornadoCoreAIFree(_ string: UnsafeMutablePointer<CChar>?) {
    free(string)
}

/// The kinds of compute units Core AI can use here: 1 for the CPU, 2 for the GPU, 4 for the Neural Engine.
@_cdecl("tornado_coreai_compute_units")
public func tornadoCoreAIComputeUnits() -> Int32 {
    ComputeUnitKind.availableKinds.reduce(0) { $0 | ($1 == .cpu ? 1 : $1 == .gpu ? 2 : 4) }
}

/// Loads a function of an .aimodel. `unit`: 0 for Core AI's default, 1 for the CPU only, 2 to prefer
/// the GPU, 4 to prefer the Neural Engine. Sets `model` and `description`: a line for every feature,
/// with its role, type, shape and name separated by tabs.
@_cdecl("tornado_coreai_load")
public func tornadoCoreAILoad(_ path: UnsafePointer<CChar>, _ functionName: UnsafePointer<CChar>, _ unit: Int32,
                              _ model: UnsafeMutablePointer<UnsafeMutableRawPointer?>,
                              _ description: UnsafeMutablePointer<UnsafeMutablePointer<CChar>?>) -> UnsafeMutablePointer<CChar>? {
    let url = URL(fileURLWithPath: String(cString: path))
    let name = String(cString: functionName)
    let options: SpecializationOptions
    switch unit {
    case 1: options = .cpuOnly
    case 2: options = SpecializationOptions(preferredComputeUnitKind: .gpu)
    case 4: options = SpecializationOptions(preferredComputeUnitKind: .neuralEngine)
    default: options = .default
    }
    do {
        let open = {
            let loaded = try blocking { try await AIModel(contentsOf: url, options: options) }
            return (loaded, try loaded.loadFunction(named: name))
        }
        let (loaded, found): (AIModel, InferenceFunction?)
        do {
            (loaded, found) = try open()
        } catch {
            // Core AI's cache is shared by programs with the same bundle identifier, such as the Java of every
            // vendor, but the Neural Engine refuses an entry that a program of another signer made (macOS 27.2).
            // Specialize the model again, for this program.
            do {
                try AIModelCache.default.deleteEntry(for: url, options: options)
            } catch _ {
                throw error
            }
            (loaded, found) = try open()
        }
        guard let function = found else {
            throw BridgeError("it has no function \(name), only \(loaded.functionNames.joined(separator: ", "))")
        }
        let m = try Model(function: function)
        description.pointee = strdup(m.features.map {
            "\($0.role.rawValue)\t\($0.type)\t\($0.shape.map(String.init).joined(separator: ","))\t\($0.name)"
        }.joined(separator: "\n"))
        model.pointee = Unmanaged.passRetained(m).toOpaque()
        return nil
    } catch {
        return message(error)
    }
}

@_cdecl("tornado_coreai_release_model")
public func tornadoCoreAIReleaseModel(_ model: UnsafeMutableRawPointer) {
    Unmanaged<Model>.fromOpaque(model).release()
}

/// A stream that encodes on an MTLCommandQueue.
@_cdecl("tornado_coreai_new_stream")
public func tornadoCoreAINewStream(_ queue: UnsafeMutableRawPointer) -> UnsafeMutableRawPointer {
    Unmanaged.passRetained(StreamBox(metal(queue, (any MTLCommandQueue).self))).toOpaque()
}

/// Waits for the work encoded on a stream, then releases it.
@_cdecl("tornado_coreai_release_stream")
public func tornadoCoreAIReleaseStream(_ stream: UnsafeMutableRawPointer) {
    object(stream, StreamBox.self).wait()
    Unmanaged<StreamBox>.fromOpaque(stream).release()
}

/// Encodes one run of a model: an MTLBuffer and a byte offset for every feature. `wait`: 0 to return
/// once it is encoded, 1 once it has finished, 2 to also wait for the command queue before encoding it.
@_cdecl("tornado_coreai_run")
public func tornadoCoreAIRun(_ model: UnsafeMutableRawPointer, _ stream: UnsafeMutableRawPointer, _ buffers: UnsafePointer<UnsafeMutableRawPointer>,
                             _ offsets: UnsafePointer<Int64>, _ wait: Int32) -> UnsafeMutablePointer<CChar>? {
    autoreleasepool {
        let m = object(model, Model.self), s = object(stream, StreamBox.self)
        do {
            let n = m.features.count
            let bound = (0..<n).map { metal(buffers[$0], (any MTLBuffer).self) }
            for i in 0..<n where Int(offsets[i]) + m.features[i].byteCount > bound[i].length {
                throw BridgeError("the buffer of its \(m.features[i].role.rawValue) \(m.features[i].name) is too small")
            }
            if wait == 2 { s.drain() }
            try m.encode(bound, (0..<n).map { Int(offsets[$0]) }, to: s.stream)
            if wait != 0 { s.wait() }
            return nil
        } catch {
            return message(error)
        }
    }
}

/// Whether Core AI queues this model behind the work already on a command queue, and ahead of the
/// work committed after it. On the CPU and the Neural Engine it does not: it reads the inputs as soon
/// as a run is encoded. So a run is encoded behind a closed gate, the inputs are changed, and the gate
/// is opened: a queued run sees the new inputs. Returns 1 if so, 0 if not or if it cannot tell.
@_cdecl("tornado_coreai_is_queued")
public func tornadoCoreAIIsQueued(_ model: UnsafeMutableRawPointer) -> Int32 {
    autoreleasepool {
        let m = object(model, Model.self)
        guard let device = MTLCreateSystemDefaultDevice(), let queue = device.makeCommandQueue(), let gate = device.makeSharedEvent() else { return 0 }
        var buffers: [any MTLBuffer] = [], copies: [any MTLBuffer] = []
        for f in m.features {
            guard let b = device.makeBuffer(length: blitSize(f), options: .storageModeShared),
                  let c = device.makeBuffer(length: blitSize(f), options: .storageModeShared) else { return 0 }
            buffers.append(b)
            copies.append(c)
        }
        let stream = StreamBox(queue), offsets = [Int](repeating: 0, count: buffers.count)
        func fillInputs(_ one: Bool) {
            for (f, b) in zip(m.features, buffers) where f.role == .input { fill(b, f, one) }
        }
        func clearStates() {
            for (f, b) in zip(m.features, buffers) where f.role == .state { memset(b.contents(), 0, f.byteCount) }
        }
        func outputs(_ from: [any MTLBuffer]) -> [Data] {
            zip(m.features, from).filter { $0.0.role == .output }.map { Data(bytes: $0.1.contents(), count: $0.0.byteCount) }
        }
        do {
            // What the run gives for each of the two inputs
            var expected: [[Data]] = []
            for one in [false, true] {
                fillInputs(one)
                clearStates()
                try m.encode(buffers, offsets, to: stream.stream)
                stream.wait()
                expected.append(outputs(buffers))
            }
            if expected[0] == expected[1] { return 0 }

            fillInputs(false)
            clearStates()
            guard let blocker = queue.makeCommandBuffer() else { return 0 }
            blocker.encodeWaitForEvent(gate, value: 1)
            blocker.commit()
            // Opens the gate if encoding itself waits for the queue
            let timeout = DispatchWorkItem { gate.signaledValue = 1 }
            DispatchQueue.global().asyncAfter(deadline: .now() + 0.5, execute: timeout)
            defer {
                timeout.cancel()
                gate.signaledValue = 1
                stream.wait()
            }
            try m.encode(buffers, offsets, to: stream.stream)
            if gate.signaledValue != 0 { return 0 }
            fillInputs(true)
            guard let after = queue.makeCommandBuffer(), let blit = after.makeBlitCommandEncoder() else { return 0 }
            for (i, f) in m.features.enumerated() where f.role == .output {
                blit.copy(from: buffers[i], sourceOffset: 0, to: copies[i], destinationOffset: 0, size: blitSize(f))
            }
            blit.endEncoding()
            after.commit()
            let open = gate.signaledValue == 0
            gate.signaledValue = 1
            after.waitUntilCompleted()
            return open && outputs(copies) == expected[1] ? 1 : 0
        } catch {
            return 0
        }
    }
}

/// The size of a feature rounded up to 4 bytes: macOS only copies buffers in multiples of 4.
private func blitSize(_ f: Feature) -> Int {
    max((f.byteCount + 3) / 4 * 4, 4)
}

/// Zeros, or a pattern of values from 0 to 1, which are valid for any type of input.
private func fill(_ buffer: any MTLBuffer, _ f: Feature, _ one: Bool) {
    let p = buffer.contents(), n = f.shape.reduce(1, *)
    if !one {
        memset(p, 0, f.byteCount)
        return
    }
    func set<T>(_: T.Type, _ value: (Int) -> T) {
        let q = p.assumingMemoryBound(to: T.self)
        for i in 0..<n { q[i] = value(i) }
    }
    func fraction(_ i: Int) -> Float { Float((i &* 7919) % 128 + 1) / 128 }
    switch f.type {
    case .float16: set(Float16.self) { Float16(fraction($0)) }
    case .float32: set(Float.self) { fraction($0) }
    case .float64: set(Double.self) { Double(fraction($0)) }
    case .int16: set(Int16.self) { _ in 1 }
    case .int32: set(Int32.self) { _ in 1 }
    case .int64: set(Int64.self) { _ in 1 }
    default: set(UInt8.self) { _ in 1 }
    }
}
