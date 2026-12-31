import SwiftUI

struct AdaptiveRow: Layout {
    var spacing: CGFloat = 8
    var columnSpacing: CGFloat = 8
    var alignment = HorizontalAlignment.leading
    var spreads = false

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let sizes = arrangement(proposal.width, subviews).sizes
        guard !sizes.isEmpty else { return .zero }
        if fitsInRow(proposal.width, subviews) {
            let width = rowWidth(sizes)
            return CGSize(width: spreads ? max(width, finite(proposal.width) ?? width) : width, height: sizes.map(\.height).max() ?? 0)
        }
        let widest = sizes.map(\.width).max() ?? 0
        return CGSize(
            width: spreads ? finite(proposal.width) ?? widest : widest,
            height: sizes.map(\.height).reduce(0, +) + columnSpacing * CGFloat(sizes.count - 1)
        )
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let (sizes, isRow) = arrangement(bounds.width, subviews)
        var x = bounds.minX, y = bounds.minY
        for (index, subview) in subviews.enumerated() {
            let size = sizes[index]
            if isRow {
                if spreads, index > 0, index == subviews.count - 1 { x = bounds.maxX - size.width }
                subview.place(at: CGPoint(x: x, y: bounds.midY - size.height / 2), proposal: ProposedViewSize(size))
                x += size.width + spacing
            } else {
                let left = alignment == .trailing ? bounds.maxX - size.width : bounds.minX
                subview.place(at: CGPoint(x: left, y: y), proposal: ProposedViewSize(size))
                y += size.height + columnSpacing
            }
        }
    }

    private func arrangement(_ width: CGFloat?, _ subviews: Subviews) -> (sizes: [CGSize], isRow: Bool) {
        let isRow = fitsInRow(width, subviews)
        let proposal = isRow ? ProposedViewSize.unspecified : ProposedViewSize(width: width, height: nil)
        return (subviews.map { $0.sizeThatFits(proposal) }, isRow)
    }

    private func fitsInRow(_ width: CGFloat?, _ subviews: Subviews) -> Bool {
        guard let width else { return true }
        return rowWidth(subviews.map { $0.sizeThatFits(.unspecified) }) <= width + 0.5
    }

    private func rowWidth(_ sizes: [CGSize]) -> CGFloat {
        sizes.map(\.width).reduce(0, +) + spacing * CGFloat(max(sizes.count - 1, 0))
    }

    private func finite(_ width: CGFloat?) -> CGFloat? { width.flatMap { $0.isFinite ? $0 : nil } }
}
