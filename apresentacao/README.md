# Vídeo de apresentação — ICEIBank, Sprints 1 a 4

- **Vídeo:** [`iceibank-sprint4.mp4`](iceibank-sprint4.mp4) (1920x1080, 30 fps, H.264, sem áudio: a narração é ao vivo).
- **Versão curta, só a Sprint 4:** [`iceibank-sprint4-curto.mp4`](iceibank-sprint4-curto.mp4) (4:20). Gerada com
  `node build.mjs sprint4` dentro de `video/`, que monta o projeto em `video-sprint4/`.
- **Fonte:** projeto [HyperFrames](https://hyperframes.heygen.com) em `video/`. As cenas seguem o roteiro
  (blocos 0 a 12) e mostram os prints reais de `evidencias/sprint1..4`.

Para mudar tempos, legendas ou prints: editar a lista `blocos` em `video/build.mjs`, rodar
`node build.mjs` e renderizar de novo com `npx hyperframes render -o renders/iceibank-sprint4.mp4`.
