/**
 * Selects the next case-insensitive occurrence of `term` below `root`, after the current selection,
 * wrapping around at the end. Used by the rendered tabs, which have no editor search. A match may
 * span several elements. Returns false when there is none.
 */
export function findNext(root: HTMLElement, term: string): boolean {
  const doc = root.ownerDocument;
  const selection = doc.getSelection();
  const needle = term.toLowerCase();
  if (!selection || !needle) {
    return false;
  }
  const nodes: Text[] = [];
  const starts: number[] = [];
  let text = '';
  const walker = doc.createTreeWalker(root, 4 /* NodeFilter.SHOW_TEXT */);
  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
    starts.push(text.length);
    nodes.push(node as Text);
    text += node.textContent ?? '';
  }
  const haystack = text.toLowerCase();

  const current = selection.anchorNode ? nodes.indexOf(selection.anchorNode as Text) : -1;
  const from = current < 0 ? 0 : starts[current] + selection.anchorOffset + 1;
  let at = haystack.indexOf(needle, from);
  if (at < 0) {
    at = haystack.indexOf(needle);
  }
  if (at < 0) {
    return false;
  }
  const position = (offset: number): [Text, number] => {
    let i = starts.length - 1;
    while (starts[i] > offset) i--;
    return [nodes[i], offset - starts[i]];
  };
  const [startNode, startOffset] = position(at);
  const [endNode, endOffset] = position(at + needle.length - 1);
  selection.setBaseAndExtent(startNode, startOffset, endNode, endOffset + 1);
  startNode.parentElement?.scrollIntoView?.({ block: 'nearest' });
  return true;
}
