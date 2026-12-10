# Native rich chat

Readable **bold**, *italic*, ***both***, ~~removed~~, single ~tildes~ as typed, and `inline code` with Unicode: café, 日本語, 😀.

This paragraph has a [web link](https://example.com/a?b=1&c=2), https://example.com/autolink and a [file with spaces](<src/main/java/toomanyagents/ui/AgentChatScreen.java:12>).

> A quote with **emphasis**.
>
> - A nested list
> - Another item

1. First item
2. A longer second item that should wrap without losing its indentation or skipping any copied characters.
   - Nested bullet
   - [x] Completed task
   - [ ] Open task

---

## Headings

# Heading one, long enough that it has to wrap onto a second line
## Heading two with `code`
### Heading three
#### Heading four
##### Heading five
###### Heading six

A paragraph right after a heading.

---

## Code and whitespace

```java
public class Example {
    // A very long line that must remain intact and scroll horizontally: abcdefghijklmnopqrstuvwxyz 0123456789 abcdefghijklmnopqrstuvwxyz 0123456789 abcdefghijklmnopqrstuvwxyz
    String literal = "**not bold**, [not a link](https://example.com), <tag>";

	void tabbed() { System.out.println("café 😀"); }
}
```

````text
This fence contains a shorter fence:
```java
still literal
```
````

    indented code
        with four more spaces

## Tables

| Left | Center | Right | A wide fourth column |
| :--- | :---: | ---: | --- |
| **Bold** | `code` | 123.45 | Long content that wraps inside its cell, while other cells stay aligned. |
| Escaped \| pipe | [link](https://example.com) | -1 | 日本語 😀 |
| empty below | | | |

## Images

A web image, a workspace image, pixel art, WebP, an animated GIF and a tall chart:

![Dusk over the hills](https://example.com/photos/photo.jpg?size=large)

![Workspace copy](/Users/agent/project/photo.webp) ![Tree sprite](assets/tree.png)

![Animated](animated.gif)

![Tall chart](tall-chart.png)

Failures: ![Broken file](broken.png) ![Too wide](too-wide.png) ![Missing](missing.png)

## Visualizations

::inline-vis{file="orbit.html"}

```inline-vis
<!doctype html><title>Inline gauge</title><body style="background:#111;color:#eee">72%</body>
```

## Mermaid

```mermaid
flowchart LR
    A[Markdown] --> B[Native chat]
    B --> C{Readable?}
    C -->|Yes| D[Done]
    C -->|No| A
```

```mermaid
sequenceDiagram
    User->>BB: Send message
    BB->>Minecraft: Timeline update
    Minecraft-->>User: Native rendering
```

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Working: message
    Working --> Waiting: approval needed
    Waiting --> Working: approved
    Working --> Idle: done
```

```mermaid
pie title Inventory
    "Stone" : 64
    "Oak" : 32
    "Glass" : 12
```

```mermaid
xychart-beta
    title "Blocks placed"
    x-axis [Mon, Tue, Wed, Thu, Fri]
    y-axis "Blocks" 0 --> 100
    bar [20, 45, 60, 85, 140]
    line [15, 40, 70, 80, 120]
```

```mermaid
flowchart TD
    A[Start --> B{Unclosed
```

## Literal and malformed input

<script>alert('display as text')</script>

[unsafe](javascript:alert%281%29) [command](run_command:/op) [bad](https://)

Unfinished **bold and [link](https://example.com

```unfinished
Streaming fence without a closing delimiter
