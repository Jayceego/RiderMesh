import Foundation
import NearbyConnections

final class NearbyLabTransport: LabTransport {
    static let serviceID = "com.ridermesh.connectivitylab"
    private let manager: ConnectionManager
    private let advertiser: Advertiser
    private let discoverer: Discoverer
    private weak var events: LabTransportEvents?
    private var closed = false
    private var peer: EndpointID?
    private var approvedPeer: EndpointID?
    private var verifyHandler: ((Bool) -> Void)?
    private var names: [EndpointID: String] = [:]
    private var inFlight = Set<PayloadID>()

    init(events: LabTransportEvents) {
        self.events = events
        let manager = ConnectionManager(serviceID: Self.serviceID, strategy: .cluster, queue: .main)
        self.manager = manager
        self.advertiser = Advertiser(connectionManager: manager)
        self.discoverer = Discoverer(connectionManager: manager)
        manager.delegate = self
        advertiser.delegate = self
        discoverer.delegate = self
    }

    func advertise(_ name: String) {
        advertiser.startAdvertising(using: Data(name.utf8))
        events?.status("Advertising requested; waiting for another phone")
    }

    func discover() {
        discoverer.startDiscovery()
        events?.status("Discovery requested; searching for RiderMesh")
    }
    func connect(name: String, endpoint: String) {
        guard !closed, peer == nil else { return }
        peer = endpoint
        discoverer.requestConnection(to: endpoint, using: Data(name.utf8))
    }
    func verify(endpoint: String, approved: Bool) {
        guard !closed, peer == endpoint, let confirm = verifyHandler else { return }
        verifyHandler = nil
        if approved { approvedPeer = endpoint }
        confirm(approved)
    }
    func stopDiscoveryAndAdvertising() {
        discoverer.stopDiscovery()
        advertiser.stopAdvertising()
    }
    func disconnect(_ endpoint: String) { manager.disconnect(from: endpoint) }

    func send(endpoint: String, data: Data) -> Bool {
        guard !closed, approvedPeer == endpoint, inFlight.count < 80 else { return false }
        var id = Int64.random(in: 1...Int64.max)
        while inFlight.contains(id) { id = Int64.random(in: 1...Int64.max) }
        let payloadID = id
        inFlight.insert(payloadID)
        _ = manager.send(data, to: [endpoint], id: payloadID) { [weak self] error in
            DispatchQueue.main.async {
                guard let self = self, !self.closed, let error = error,
                      self.inFlight.remove(payloadID) != nil else { return }
                self.events?.sendFailure("Send rejected: \(error.localizedDescription)")
            }
        }
        return true
    }
    func close() {
        guard !closed else { return }
        closed = true
        verifyHandler?(false); verifyHandler = nil
        approvedPeer = nil; inFlight.removeAll()
        stopDiscoveryAndAdvertising()
        if let peer = peer { manager.disconnect(from: peer) }
    }
}

extension NearbyLabTransport: AdvertiserDelegate {
    func advertiser(_ advertiser: Advertiser, didReceiveConnectionRequestFrom endpointID: EndpointID,
                    with context: Data, connectionRequestHandler: @escaping (Bool) -> Void) {
        guard !closed, peer == nil else { connectionRequestHandler(false); return }
        peer = endpointID
        names[endpointID] = String((String(data: context, encoding: .utf8) ?? "Nearby peer").prefix(80))
        // This admits only the SDK handshake; the verification-code callback still must be approved.
        connectionRequestHandler(true)
    }
}

extension NearbyLabTransport: DiscovererDelegate {
    func discoverer(_ discoverer: Discoverer, didFind endpointID: EndpointID, with context: Data) {
        guard !closed, peer == nil else { return }
        let name = String((String(data: context, encoding: .utf8) ?? "Nearby peer").prefix(80))
        names[endpointID] = name
        events?.found(endpointID, name: name)
    }
    func discoverer(_ discoverer: Discoverer, didLose endpointID: EndpointID) {
        guard !closed else { return }
        events?.lost(endpointID)
    }
}

extension NearbyLabTransport: ConnectionManagerDelegate {
    func connectionManager(_ connectionManager: ConnectionManager, didReceive verificationCode: String,
                           from endpointID: EndpointID, verificationHandler: @escaping (Bool) -> Void) {
        guard !closed, peer == endpointID, verifyHandler == nil else {
            verificationHandler(false); return
        }
        verifyHandler = verificationHandler
        events?.verification(endpointID, name: names[endpointID] ?? "Nearby peer", code: verificationCode)
    }

    func connectionManager(_ connectionManager: ConnectionManager, didReceive data: Data,
                           withID payloadID: PayloadID, from endpointID: EndpointID) {
        guard !closed, approvedPeer == endpointID else { return }
        events?.received(endpointID, data: data)
    }
    func connectionManager(_ connectionManager: ConnectionManager, didReceive stream: InputStream,
                           withID payloadID: PayloadID, from endpointID: EndpointID,
                           cancellationToken token: CancellationToken) {
        if !closed && peer == endpointID { disconnect(endpointID) }
    }
    func connectionManager(_ connectionManager: ConnectionManager, didStartReceivingResourceWithID payloadID: PayloadID,
                           from endpointID: EndpointID, at localURL: URL, withName name: String,
                           cancellationToken token: CancellationToken) {
        if !closed && peer == endpointID { disconnect(endpointID) }
    }
    func connectionManager(_ connectionManager: ConnectionManager, didReceiveTransferUpdate update: TransferUpdate,
                           from endpointID: EndpointID, forPayload payloadID: PayloadID) {
        guard !closed, inFlight.contains(payloadID) else { return }
        switch update {
        case .success: inFlight.remove(payloadID)
        case .failure, .canceled:
            inFlight.remove(payloadID); events?.sendFailure("SDK payload transfer failed or canceled")
        case .progress: break
        @unknown default: break
        }
    }
    func connectionManager(_ connectionManager: ConnectionManager, didChangeTo state: ConnectionState, for endpointID: EndpointID) {
        guard !closed, endpointID == peer else { return }
        switch state {
        case .connecting: events?.status("Pairing handshake in progress")
        case .connected:
            if approvedPeer == endpointID { events?.connected(endpointID) }
            else { disconnect(endpointID); events?.error("Unverified connection refused") }
        case .disconnected, .rejected:
            peer = nil; approvedPeer = nil; verifyHandler = nil; inFlight.removeAll()
            events?.disconnected(endpointID, reason: "Nearby link disconnected or rejected")
        @unknown default:
            events?.error("Unrecognized connection state")
        }
    }
}
