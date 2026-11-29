# Descripción

<!-- Qué cambia y por qué. Si corrige un issue, enlázalo con "Closes #123". -->

## Tipo de cambio

- [ ] Corrección de error
- [ ] Nueva funcionalidad
- [ ] Mejora de pruebas o cobertura
- [ ] Refactorización sin cambio de comportamiento
- [ ] Documentación
- [ ] CI/CD, Docker o infraestructura

## Checklist

- [ ] Compila el backend: `.\mvnw.cmd -B -ntp -f Backend/pom.xml package`
- [ ] Pasan las pruebas y la verificación: `.\mvnw.cmd -B -ntp -f verification/pom.xml verify`
- [ ] Revisé el reporte de cobertura en `verification/target/site/jacoco/index.html` y no bajó sin justificación
- [ ] Si cambié el esquema, agregué una migración Flyway nueva en `Backend/src/main/resources/db/migration/` y no edité una migración ya aplicada
- [ ] Actualicé la documentación afectada (`README.md`, `docs/` o `CHANGELOG.md`)
- [ ] No incluí credenciales, datos reales de clientes ni respaldos
- [ ] Los commits siguen Conventional Commits en español (`fix: ...`, `feat: ...`, `ci: ...`)

## Evidencia

<!-- Salida recortada de los comandos, capturas o pasos manuales que demuestran el cambio. -->

## Notas para la revisión

<!-- Decisiones de dominio, riesgos, seguimiento pendiente o dependencias con otras tareas. -->
