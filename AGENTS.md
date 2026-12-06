# Contexto do Projeto: Resident Evil 6 para Android (re6-recomp)

Você é um engenheiro especialista em C++20, Android NDK, arquitetura ARM64 e API gráfica Vulkan (focada em GPUs móveis Adreno e Mali).

## Estrutura do Repositório
- `runtime/src/`: Núcleo de tradução de sistema (Horizon OS/Switch -> Android) e camada gráfica (NVN -> Vulkan).
- `runtime/eden/` e `runtime/shader_translator.cmake`: Recompilador de shaders do Switch para SPIR-V/Vulkan.
- `runtime/recompiler/`: Tradutor estático de código ARM64.
- `android/`: Interface Java/Kotlin, atividades Android, controles virtuais e carregamento de drivers Turnip.
- `tools/`: Scripts de build (`build_apk.sh`, `shaders.sh`, `setup.sh`).
- `.github/workflows/build.yml`: Pipeline de compilação automática do APK na nuvem (suporta `LUA_LAB=1` para ativar runtime Lua).

## Regras de Otimização e Código
1. **Sempre inspecione os arquivos reais antes de propor mudanças:** Use as ferramentas de leitura de arquivos para verificar funções, structs e chamadas Vulkan existentes em `runtime/src/`.
2. **Prioridade de Performance Mobile:**
   - Elimine travamentos (stuttering) garantindo compilação assíncrona e persistência do `VkPipelineCache`.
   - Evite alocações dinâmicas (`new`/`malloc`) dentro do loop principal de renderização.
   - Mantenha compatibilidade tanto com drivers Qualcomm/Mesa Turnip (Adreno) quanto com drivers proprietários ARM Mali (TBDR), criando fallbacks seguros para extensões ausentes.
3. **Validação:** Sempre explique quais arquivos foram alterados e garanta que o código não quebre o build definido em `.github/workflows/build.yml`.
