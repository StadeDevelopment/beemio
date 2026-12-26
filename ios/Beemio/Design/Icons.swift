import SwiftUI

enum BeemIcon: String, CaseIterable {
    case faceID = "faceid"
    case arrowBack = "ArrowBack"
    case arrowDownwardOutlined = "ArrowDownwardOutlined"
    case arrowUpwardOutlined = "ArrowUpwardOutlined"
    case backspace = "Backspace"
    case check = "Check"
    case checkCircleOutlined = "CheckCircleOutlined"
    case chevronRight = "ChevronRight"
    case closeOutlined = "CloseOutlined"
    case computer = "Computer"
    case contentCopy = "ContentCopy"
    case contentCopyOutlined = "ContentCopyOutlined"
    case contentPasteOutlined = "ContentPasteOutlined"
    case deleteOutlineOutlined = "DeleteOutlineOutlined"
    case descriptionOutlined = "DescriptionOutlined"
    case desktopWindows = "DesktopWindows"
    case devices = "Devices"
    case devicesOutlined = "DevicesOutlined"
    case editOutlined = "EditOutlined"
    case email = "Email"
    case fileUploadOutlined = "FileUploadOutlined"
    case fingerprint = "Fingerprint"
    case folder = "Folder"
    case grid3x3 = "Grid3x3"
    case info = "Info"
    case key = "Key"
    case laptop = "Laptop"
    case linkOutlined = "LinkOutlined"
    case lock = "Lock"
    case logout = "Logout"
    case notesOutlined = "NotesOutlined"
    case openInNew = "OpenInNew"
    case palette = "Palette"
    case person = "Person"
    case phoneAndroid = "PhoneAndroid"
    case photoLibraryOutlined = "PhotoLibraryOutlined"
    case globe = "Public"
    case reportProblem = "ReportProblem"
    case send = "Send"
    case sendOutlined = "SendOutlined"
    case settings = "Settings"
    case settingsOutlined = "SettingsOutlined"
    case shareOutlined = "ShareOutlined"
    case swapVert = "SwapVert"
    case swapVertOutlined = "SwapVertOutlined"
    case syncOutlined = "SyncOutlined"
    case timer = "Timer"
    case translate = "Translate"
    case warningAmber = "WarningAmber"
    case warningAmberOutlined = "WarningAmberOutlined"
    case wifi = "Wifi"
}

struct Icon: View {
    let icon: BeemIcon
    let size: CGFloat

    init(_ icon: BeemIcon, size: CGFloat = 24) {
        self.icon = icon
        self.size = size
    }

    var body: some View {
        (icon == .faceID ? Image(systemName: icon.rawValue) : Image("Icon" + icon.rawValue))
            .resizable()
            .renderingMode(.template)
            .scaledToFit()
            .frame(width: size, height: size)
            .accessibilityHidden(true)
    }
}
