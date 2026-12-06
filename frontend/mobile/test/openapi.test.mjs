import assert from 'node:assert/strict';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import SwaggerParser from '@apidevtools/swagger-parser';

const contract = fileURLToPath(new URL('../../../docs/openapi/nexora-saas-v1.yaml', import.meta.url));

test('validates the SaaS OpenAPI contract and its internal references', async () => {
  const api = await SwaggerParser.validate(contract, { resolve: { external: false } });
  const schemas = api.components.schemas;
  assert.equal(schemas.CoursePublicationRequest.properties.currency.default, 'EUR');
  assert.equal(schemas.PublicCourseCatalogItem.properties.companyBranding.type, 'object');
  assert.equal(schemas.TutorMessage.properties.seq.description,
    'Consecutivo dentro de la conversación, asignado por la base de datos');
});
