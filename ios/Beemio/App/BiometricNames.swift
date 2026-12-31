import StadeSecurity

extension BiometricAvailability {
    private var kind: BiometricKind? {
        switch self {
        case .ready(let kind), .notEnrolled(let kind): kind
        case .unavailable: nil
        }
    }

    var name: String {
        switch kind {
        case .touchID: "Touch ID"
        case .opticID: "Optic ID"
        case .faceID, nil: "Face ID"
        }
    }

    var icon: BeemIcon {
        switch kind {
        case .touchID: .fingerprint
        case .faceID, .opticID, nil: .faceID
        }
    }
}
