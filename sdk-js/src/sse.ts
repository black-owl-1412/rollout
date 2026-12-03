/**
 * Turns the lines of a server-sent events stream into (event, data) pairs: fields end at a blank line, several data
 * lines are joined with newlines, lines starting with ':' are comments (the server's heartbeats).
 */
export class SseParser {
  private event = "message";
  private data: string[] = [];

  constructor(private readonly onEvent: (event: string, data: string) => void) {}

  line(line: string): void {
    if (line === "") {
      if (this.data.length > 0) this.onEvent(this.event, this.data.join("\n"));
      this.event = "message";
      this.data = [];
      return;
    }
    if (line.startsWith(":")) return;
    const colon = line.indexOf(":");
    const field = colon < 0 ? line : line.slice(0, colon);
    let value = colon < 0 ? "" : line.slice(colon + 1);
    if (value.startsWith(" ")) value = value.slice(1);
    if (field === "event") this.event = value;
    else if (field === "data") this.data.push(value);
  }
}
