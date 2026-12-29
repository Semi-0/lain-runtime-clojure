# Distribution notices

The Lain model builds on Alexey Radul and Gerald Jay Sussman's *The Art of the
Propagator*. Lain's independently implemented code is MIT. The renderer and
the bundled dependencies have their own terms.

## Renderer

The terminal uses the customized Vijual implementation from Wired. It includes
code from Conrad Barski's GPLv3-licensed Vijual. The current candidate loads
the renderer directly into the Clojure runtime, whose license is EPL-1.0.
Public distribution of that combination requires a resolved integration path.
[Vijual source and license](https://github.com/drcode/vijual/blob/4482882baf9fc657d09629b8235ceb10dfe64d32/README) ·
[Eclipse compatibility FAQ](https://www.eclipse.org/legal/epl/faq/#32)

## Java and JVM libraries

The Temurin JRE includes its notices and licenses under `jre/legal`. The audited
preview used 17.0.21.1+2. Its corresponding source and build scripts are available
from Adoptium. [Source archive](https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jdk-sources_17.0.21.1_2.tar.gz) ·
[Build scripts](https://github.com/adoptium/temurin-build/commit/8d9fd6fa96e5066571a13823b07c2934e5958d8b)

The audited preview bundled these JVM libraries. Their names and versions should
be checked against the archive selected for release, and the final distribution
should include the applicable license texts, notices, and source materials.

| Library | Version | License |
| --- | --- | --- |
| Meander epsilon | 0.0.650 | MIT |
| Clojure | 1.12.4 | EPL-1.0 |
| edamame | 1.6.42 | EPL-1.0 |
| clj-uuid | 0.2.5 | EPL-1.0 |
| core.specs.alpha | 0.4.74 | EPL-1.0 |
| spec.alpha | 0.5.238 | EPL-1.0 |
| tools.reader | 1.5.2 | EPL-1.0 |
| primitive-math | 1.0.1 | MIT |
