export interface Competence {
  id: string;
  code: string;
  name: string;
}

export interface DepartmentConfig {
  id: string;
  name: string;
  shortName: string;
  competences: Competence[];
  defaultSubjectCoefs: Record<string, number>;
  semesterCoefs: Record<string, Record<string, number>>;
  keywords: string[];
}

export const IUT_DEPARTMENTS: DepartmentConfig[] = [
  {
    id: 'info',
    name: 'BUT Informatique',
    shortName: 'Informatique',
    competences: [
      { id: 'c1', code: 'UE 1', name: "Réaliser un développement d'application" },
      { id: 'c2', code: 'UE 2', name: 'Optimiser des applications informatiques' },
      { id: 'c3', code: 'UE 3', name: 'Administrer des systèmes communicants' },
      { id: 'c4', code: 'UE 4', name: "Gérer des données de l'information" },
      { id: 'c5', code: 'UE 5', name: 'Conduire un projet informatique' },
      { id: 'c6', code: 'UE 6', name: "Collaborer au sein d'une équipe informatique" }
    ],
    defaultSubjectCoefs: {
      'R1.01': 4.0, 'R1.02': 3.0, 'R1.03': 2.0, 'R1.04': 2.0, 'R1.05': 3.0, 'R1.06': 3.0,
      'R1.07': 3.0, 'R1.08': 2.0, 'R1.09': 1.5, 'R1.10': 1.5, 'R1.11': 1.5,
      SAE: 5.0, SAÉ: 5.0, STAGE: 10.0, PORTFOLIO: 3.0
    },
    semesterCoefs: {
      S1: {
        'R1.01': 4.0, 'R1.02': 3.0, 'R1.03': 2.0, 'R1.04': 2.0, 'R1.05': 3.0,
        'R1.06': 3.0, 'R1.07': 3.0, 'R1.08': 2.0, 'R1.09': 1.5, 'R1.10': 1.5, 'R1.11': 1.5,
        'SAE 1.01': 5.0, 'SAE 1.02': 5.0, SAE: 5.0, SAÉ: 5.0
      },
      S2: {
        'R2.01': 4.0, 'R2.02': 3.0, 'R2.03': 2.0, 'R2.04': 2.0, 'R2.05': 2.0,
        'R2.06': 2.5, 'R2.07': 2.5, 'R2.08': 2.0, 'R2.09': 2.0, 'R2.10': 1.5,
        'R2.11': 1.5, 'R2.12': 1.5, 'R2.13': 1.5, 'R2.14': 1.5,
        'SAE 2.01': 5.0, 'SAE 2.02': 5.0, SAE: 5.0, SAÉ: 5.0
      },
      S3: {
        'R3.01': 4.0, 'R3.02': 4.0, 'R3.03': 3.0, 'R3.04': 3.0, 'R3.05': 3.0,
        'R3.06': 2.5, 'R3.07': 3.0, 'R3.08': 2.5, 'R3.09': 2.0, 'R3.10': 2.0,
        'R3.11': 1.5, 'R3.12': 1.5, 'R3.13': 1.5, 'R3.14': 1.0,
        'SAE 3.01': 5.0, 'SAE 3.02': 5.0, SAE: 5.0, SAÉ: 5.0
      },
      S4: {
        'R4.01': 4.0, 'R4.02': 3.5, 'R4.03': 3.5, 'R4.04': 3.0, 'R4.05': 2.5,
        'R4.06': 2.5, 'R4.07': 2.5, 'R4.08': 1.5, 'R4.09': 1.5, 'R4.10': 1.5,
        'SAE 4.01': 5.0, SAE: 5.0, SAÉ: 5.0, STAGE: 8.0
      },
      S5: {
        'R5.01': 4.0, 'R5.02': 4.0, 'R5.03': 3.0, 'R5.04': 3.0,
        'R5.05': 2.0, 'R5.06': 2.0, 'SAE 5.01': 6.0, PORTFOLIO: 3.0, SAE: 5.0, SAÉ: 5.0
      },
      S6: {
        STAGE: 10.0, ALTERNANCE: 10.0, 'R6.01': 3.0, 'R6.02': 3.0,
        'SAE 6.01': 6.0, PORTFOLIO: 4.0, SAE: 5.0, SAÉ: 5.0
      }
    },
    keywords: [
      'informatique', 'algo', 'programmation', 'développement', 'bdd', 'données',
      'système', 'web', 'r1.01', 'r1.02', 'r1.05', 'r2.01', 'r3.01', 'r4.01', 'r5.01',
      'java', 'sql', 'python', 'réseau', 'sae 1', 'sae 2', 'sae 3', 'sae 4'
    ]
  },
  {
    id: 'geii',
    name: 'BUT GEII (Génie Électrique & Info Industrielle)',
    shortName: 'GEII',
    competences: [
      { id: 'c1', code: 'UE 1', name: "Concevoir la partie GEII d'un système" },
      { id: 'c2', code: 'UE 2', name: "Vérifier la partie GEII d'un système" },
      { id: 'c3', code: 'UE 3', name: "Maintenir la partie GEII d'un système" },
      { id: 'c4', code: 'UE 4', name: 'Implanter un système matériel ou logiciel' }
    ],
    defaultSubjectCoefs: {
      'R1.01': 1.5, 'R1.02': 1.5, 'R1.03': 1.5, 'R1.04': 3.5, 'R1.05': 3.0,
      'R1.06': 4.0, 'R1.07': 4.0, 'R1.08': 3.5, 'R1.09': 3.5,
      SAE: 5.0, SAÉ: 5.0, STAGE: 10.0
    },
    semesterCoefs: {
      S1: { 'R1.01': 1.5, 'R1.02': 1.5, 'R1.03': 1.5, 'R1.04': 3.5, 'R1.05': 3.0, 'R1.06': 4.0, 'R1.07': 4.0, 'R1.08': 3.5, 'R1.09': 3.5, 'SAE 1.01': 5.0, 'SAE 1.02': 5.0, SAE: 5.0 },
      S2: { 'R2.01': 1.5, 'R2.02': 1.5, 'R2.03': 1.5, 'R2.04': 3.5, 'R2.05': 3.0, 'R2.06': 4.0, 'R2.07': 4.0, 'R2.08': 3.5, 'R2.09': 3.5, 'SAE 2.01': 5.0, 'SAE 2.02': 5.0, SAE: 5.0 },
      S3: { 'R3.01': 1.5, 'R3.02': 1.5, 'R3.03': 3.0, 'R3.04': 4.0, 'R3.05': 4.0, 'R3.06': 3.5, 'R3.07': 3.5, 'SAE 3.01': 5.0, SAE: 5.0 },
      S4: { 'R4.01': 1.5, 'R4.02': 1.5, 'R4.03': 3.5, 'R4.04': 3.5, 'R4.05': 3.5, 'SAE 4.01': 5.0, STAGE: 8.0, SAE: 5.0 },
      S5: { 'R5.01': 3.5, 'R5.02': 3.5, 'R5.03': 3.0, 'SAE 5.01': 6.0, SAE: 5.0 },
      S6: { STAGE: 10.0, ALTERNANCE: 10.0, 'SAE 6.01': 6.0, SAE: 5.0 }
    },
    keywords: ['geii', 'électrique', 'circuits', 'électronique', 'embarqué', 'automatisme', 'énergie', 'signal', 'puissance']
  },
  {
    id: 'gea',
    name: 'BUT GEA (Gestion des Entreprises & Administrations)',
    shortName: 'GEA',
    competences: [
      { id: 'c1', code: 'UE 1', name: "Gérer les opérations de l'organisation" },
      { id: 'c2', code: 'UE 2', name: 'Contrôler et mesurer la performance' },
      { id: 'c3', code: 'UE 3', name: 'Piloter les relations avec les parties prenantes' }
    ],
    defaultSubjectCoefs: {
      'R1.01': 2.5, 'R1.02': 2.5, 'R1.03': 4.0, 'R1.04': 3.5, 'R1.05': 3.0,
      'R1.06': 3.0, 'R1.07': 3.0, 'R1.08': 2.0, 'R1.09': 1.5, 'R1.10': 1.5,
      SAE: 5.0, SAÉ: 5.0, STAGE: 10.0
    },
    semesterCoefs: {
      S1: { 'R1.01': 2.5, 'R1.02': 2.5, 'R1.03': 4.0, 'R1.04': 3.5, 'R1.05': 3.0, 'R1.06': 3.0, 'R1.07': 3.0, 'R1.08': 2.0, 'R1.09': 1.5, 'R1.10': 1.5, 'SAE 1.01': 5.0, SAE: 5.0 },
      S2: { 'R2.01': 2.5, 'R2.02': 3.0, 'R2.03': 3.5, 'R2.04': 3.5, 'R2.05': 4.0, 'R2.06': 3.5, 'R2.07': 3.0, 'R2.08': 2.0, 'R2.09': 1.5, 'R2.10': 1.5, 'SAE 2.01': 5.0, SAE: 5.0 },
      S3: { 'R3.01': 3.5, 'R3.02': 3.5, 'R3.03': 3.0, 'R3.04': 3.0, 'R3.05': 2.5, 'R3.06': 2.5, 'R3.07': 2.0, 'R3.08': 1.5, 'SAE 3.01': 5.0, SAE: 5.0 },
      S4: { 'R4.01': 3.5, 'R4.02': 3.5, 'R4.03': 3.0, 'R4.04': 3.0, 'SAE 4.01': 5.0, STAGE: 8.0, SAE: 5.0 },
      S5: { 'R5.01': 3.5, 'R5.02': 3.5, 'R5.03': 3.0, 'SAE 5.01': 6.0, SAE: 5.0 },
      S6: { STAGE: 10.0, ALTERNANCE: 10.0, 'SAE 6.01': 6.0, SAE: 5.0 }
    },
    keywords: ['gea', 'comptabilité', 'finance', 'fiscalité', 'gestion', 'droit', 'marketing', 'rh', 'audit', 'économie']
  },
  {
    id: 'tc',
    name: 'BUT TC (Techniques de Commercialisation)',
    shortName: 'Techniques de Co.',
    competences: [
      { id: 'c1', code: 'UE 1', name: 'Conduire les actions marketing' },
      { id: 'c2', code: 'UE 2', name: 'Vendre et négocier' },
      { id: 'c3', code: 'UE 3', name: 'Communiquer commercialement' }
    ],
    defaultSubjectCoefs: {
      'R1.01': 4.0, 'R1.02': 3.5, 'R1.03': 4.0, 'R1.04': 3.0, 'R1.05': 3.0,
      'R1.06': 2.5, 'R1.07': 2.5, 'R1.08': 1.5, 'R1.09': 1.5, SAE: 5.0, STAGE: 10.0
    },
    semesterCoefs: {
      S1: { 'R1.01': 4.0, 'R1.02': 3.5, 'R1.03': 4.0, 'R1.04': 3.0, 'R1.05': 3.0, 'R1.06': 2.5, 'R1.07': 2.5, 'R1.08': 1.5, 'R1.09': 1.5, 'SAE 1.01': 5.0, SAE: 5.0 },
      S2: { 'R2.01': 4.0, 'R2.02': 3.5, 'R2.03': 4.0, 'R2.04': 3.0, 'R2.05': 3.0, 'R2.06': 2.5, 'R2.07': 1.5, 'R2.08': 1.5, 'SAE 2.01': 5.0, SAE: 5.0 },
      S3: { 'R3.01': 4.0, 'R3.02': 3.5, 'R3.03': 3.5, 'R3.04': 3.0, 'R3.05': 2.5, 'R3.06': 1.5, 'SAE 3.01': 5.0, SAE: 5.0 },
      S4: { 'R4.01': 3.5, 'R4.02': 3.5, 'SAE 4.01': 5.0, STAGE: 8.0, SAE: 5.0 },
      S5: { 'R5.01': 3.5, 'R5.02': 3.5, 'SAE 5.01': 6.0, SAE: 5.0 },
      S6: { STAGE: 10.0, ALTERNANCE: 10.0, 'SAE 6.01': 6.0, SAE: 5.0 }
    },
    keywords: ['tc', 'commercialisation', 'marketing', 'vente', 'négociation', 'commerce', 'relation client', 'distribution']
  },
  {
    id: 'chimie',
    name: 'BUT Chimie',
    shortName: 'Chimie',
    competences: [
      { id: 'c1', code: 'UE 1', name: 'Analyser des échantillons chimiques' },
      { id: 'c2', code: 'UE 2', name: 'Synthétiser des molécules' },
      { id: 'c3', code: 'UE 3', name: 'Élaborer des matériaux / formulation' }
    ],
    defaultSubjectCoefs: {
      'R1.01': 4.0, 'R1.02': 4.0, 'R1.03': 3.5, 'R1.04': 3.0, 'R1.05': 3.0,
      'R1.06': 3.0, 'R1.07': 1.5, 'R1.08': 1.5, SAE: 5.0, STAGE: 10.0
    },
    semesterCoefs: {
      S1: { 'R1.01': 4.0, 'R1.02': 4.0, 'R1.03': 3.5, 'R1.04': 4.0, 'R1.05': 3.0, 'R1.06': 2.5, 'R1.07': 3.0, 'R1.08': 2.5, 'R1.09': 2.5, 'R1.10': 2.0, 'R1.11': 1.5, 'R1.12': 1.5, 'R1.13': 1.5, 'R1.14': 2.5, 'SAE 1.01': 5.0, 'SAE 1.02': 5.0, 'SAE 1.03': 5.0, SAE: 5.0 },
      S2: { 'R2.01': 4.0, 'R2.02': 4.0, 'R2.03': 3.5, 'R2.04': 3.0, 'R2.05': 3.0, 'R2.06': 3.0, 'R2.07': 1.5, 'R2.08': 1.5, 'SAE 2.01': 5.0, SAE: 5.0 },
      S3: { 'R3.01': 4.0, 'R3.02': 4.0, 'R3.03': 3.5, 'R3.04': 3.0, 'R3.05': 3.0, 'SAE 3.01': 5.0, SAE: 5.0 },
      S4: { 'R4.01': 3.5, 'R4.02': 3.5, 'SAE 4.01': 5.0, STAGE: 8.0, SAE: 5.0 },
      S5: { 'R5.01': 3.5, 'R5.02': 3.5, 'SAE 5.01': 6.0, SAE: 5.0 },
      S6: { STAGE: 10.0, ALTERNANCE: 10.0, 'SAE 6.01': 6.0, SAE: 5.0 }
    },
    keywords: ['chimie', 'organique', 'minérale', 'analytique', 'synthèse', 'spectroscopie', 'molécule', 'laboratoire']
  },
  {
    id: 'gb',
    name: 'BUT Génie Biologique',
    shortName: 'Génie Bio',
    competences: [
      { id: 'c1', code: 'UE 1', name: 'Réaliser des analyses en biologie' },
      { id: 'c2', code: 'UE 2', name: 'Expérimenter dans le génie biologique' },
      { id: 'c3', code: 'UE 3', name: 'Animer la qualité et sécurité biologique' }
    ],
    defaultSubjectCoefs: {
      'R1.01': 4.0, 'R1.02': 4.0, 'R1.03': 3.5, 'R1.04': 3.5, 'R1.05': 3.0,
      'R1.06': 3.0, 'R1.07': 1.5, 'R1.08': 1.5, SAE: 5.0, STAGE: 10.0
    },
    semesterCoefs: {
      S1: { 'R1.01': 4.0, 'R1.02': 4.0, 'R1.03': 3.5, 'R1.04': 3.5, 'R1.05': 3.0, 'R1.06': 3.0, 'R1.07': 1.5, 'R1.08': 1.5, 'SAE 1.01': 5.0, SAE: 5.0 },
      S2: { 'R2.01': 4.0, 'R2.02': 4.0, 'R2.03': 3.5, 'R2.04': 3.0, 'R2.05': 3.0, 'R2.06': 3.0, 'R2.07': 1.5, 'R2.08': 1.5, 'SAE 2.01': 5.0, SAE: 5.0 },
      S3: { 'R3.01': 4.0, 'R3.02': 4.0, 'R3.03': 3.5, 'SAE 3.01': 5.0, SAE: 5.0 },
      S4: { 'R4.01': 3.5, 'R4.02': 3.5, 'SAE 4.01': 5.0, STAGE: 8.0, SAE: 5.0 },
      S5: { 'R5.01': 3.5, 'R5.02': 3.5, 'SAE 5.01': 6.0, SAE: 5.0 },
      S6: { STAGE: 10.0, ALTERNANCE: 10.0, 'SAE 6.01': 6.0, SAE: 5.0 }
    },
    keywords: ['biologie', 'biochimie', 'microbiologie', 'génie biologique', 'cellulaire', 'physiologie', 'agronomie']
  },
  {
    id: 'gmp',
    name: 'BUT GMP (Génie Mécanique & Productique)',
    shortName: 'GMP',
    competences: [
      { id: 'c1', code: 'UE 1', name: 'Spécifier un produit mécanique' },
      { id: 'c2', code: 'UE 2', name: 'Développer un produit mécanique' },
      { id: 'c3', code: 'UE 3', name: 'Réaliser et usiner un produit mécanique' }
    ],
    defaultSubjectCoefs: {
      'R1.01': 4.0, 'R1.02': 4.0, 'R1.03': 3.5, 'R1.04': 3.5, 'R1.05': 3.0,
      'R1.06': 2.5, 'R1.07': 3.0, 'R1.08': 1.5, 'R1.09': 1.5, SAE: 5.0, STAGE: 10.0
    },
    semesterCoefs: {
      S1: { 'R1.01': 4.0, 'R1.02': 4.0, 'R1.03': 3.5, 'R1.04': 3.5, 'R1.05': 3.0, 'R1.06': 2.5, 'R1.07': 3.0, 'R1.08': 1.5, 'R1.09': 1.5, 'SAE 1.01': 5.0, SAE: 5.0 },
      S2: { 'R2.01': 4.0, 'R2.02': 4.0, 'R2.03': 3.5, 'R2.04': 3.5, 'R2.05': 3.0, 'R2.06': 3.0, 'R2.07': 3.0, 'R2.08': 1.5, 'R2.09': 1.5, 'SAE 2.01': 5.0, SAE: 5.0 },
      S3: { 'R3.01': 4.0, 'R3.02': 3.5, 'R3.03': 3.5, 'R3.04': 3.0, 'R3.05': 3.0, 'SAE 3.01': 5.0, SAE: 5.0 },
      S4: { 'R4.01': 3.5, 'R4.02': 3.5, 'SAE 4.01': 5.0, STAGE: 8.0, SAE: 5.0 },
      S5: { 'R5.01': 3.5, 'R5.02': 3.5, 'SAE 5.01': 6.0, SAE: 5.0 },
      S6: { STAGE: 10.0, ALTERNANCE: 10.0, 'SAE 6.01': 6.0, SAE: 5.0 }
    },
    keywords: ['gmp', 'mécanique', 'productique', 'cao', 'rdm', 'usinage', 'matériaux', 'dimensionnement']
  },
  {
    id: 'gccd',
    name: 'BUT Génie Civil - Construction Durable',
    shortName: 'Génie Civil',
    competences: [
      { id: 'c1', code: 'UE 1', name: 'Élaborer des solutions techniques de BTP' },
      { id: 'c2', code: 'UE 2', name: 'Dimensionner des ouvrages et structures' },
      { id: 'c3', code: 'UE 3', name: 'Organiser et superviser un chantier' }
    ],
    defaultSubjectCoefs: {
      'R1.01': 4.0, 'R1.02': 3.5, 'R1.03': 3.5, 'R1.04': 3.0, 'R1.05': 3.0,
      'R1.06': 3.0, 'R1.07': 3.0, 'R1.08': 1.5, 'R1.09': 1.5, SAE: 5.0, STAGE: 10.0
    },
    semesterCoefs: {
      S1: { 'R1.01': 4.0, 'R1.02': 3.5, 'R1.03': 3.5, 'R1.04': 3.0, 'R1.05': 3.0, 'R1.06': 3.0, 'R1.07': 3.0, 'R1.08': 1.5, 'R1.09': 1.5, 'SAE 1.01': 5.0, SAE: 5.0 },
      S2: { 'R2.01': 4.0, 'R2.02': 3.5, 'R2.03': 3.5, 'R2.04': 3.0, 'R2.05': 3.0, 'R2.06': 3.0, 'R2.07': 3.0, 'R2.08': 1.5, 'R2.09': 1.5, 'SAE 2.01': 5.0, SAE: 5.0 },
      S3: { 'R3.01': 4.0, 'R3.02': 3.5, 'R3.03': 3.5, 'SAE 3.01': 5.0, SAE: 5.0 },
      S4: { 'R4.01': 3.5, 'R4.02': 3.5, 'SAE 4.01': 5.0, STAGE: 8.0, SAE: 5.0 },
      S5: { 'R5.01': 3.5, 'R5.02': 3.5, 'SAE 5.01': 6.0, SAE: 5.0 },
      S6: { STAGE: 10.0, ALTERNANCE: 10.0, 'SAE 6.01': 6.0, SAE: 5.0 }
    },
    keywords: ['génie civil', 'btp', 'bâtiment', 'construction', 'chantier', 'béton', 'structures', 'topographie']
  },
  {
    id: 'gim',
    name: 'BUT GIM (Génie Industriel & Maintenance)',
    shortName: 'GIM',
    competences: [
      { id: 'c1', code: 'UE 1', name: 'Maintenir les installations industrielles' },
      { id: 'c2', code: 'UE 2', name: 'Améliorer les processus industriels' },
      { id: 'c3', code: 'UE 3', name: 'Installer des équipements pluritechniques' }
    ],
    defaultSubjectCoefs: {
      'R1.01': 4.0, 'R1.02': 3.5, 'R1.03': 3.5, 'R1.04': 3.0, 'R1.05': 3.0,
      'R1.06': 3.0, 'R1.07': 1.5, 'R1.08': 1.5, SAE: 5.0, STAGE: 10.0
    },
    semesterCoefs: {
      S1: { 'R1.01': 4.0, 'R1.02': 3.5, 'R1.03': 3.5, 'R1.04': 3.0, 'R1.05': 3.0, 'R1.06': 3.0, 'R1.07': 1.5, 'R1.08': 1.5, 'SAE 1.01': 5.0, SAE: 5.0 },
      S2: { 'R2.01': 4.0, 'R2.02': 3.5, 'R2.03': 3.5, 'R2.04': 3.0, 'R2.05': 3.0, 'R2.06': 3.0, 'R2.07': 1.5, 'R2.08': 1.5, 'SAE 2.01': 5.0, SAE: 5.0 },
      S3: { 'R3.01': 4.0, 'R3.02': 3.5, 'R3.03': 3.5, 'SAE 3.01': 5.0, SAE: 5.0 },
      S4: { 'R4.01': 3.5, 'R4.02': 3.5, 'SAE 4.01': 5.0, STAGE: 8.0, SAE: 5.0 },
      S5: { 'R5.01': 3.5, 'R5.02': 3.5, 'SAE 5.01': 6.0, SAE: 5.0 },
      S6: { STAGE: 10.0, ALTERNANCE: 10.0, 'SAE 6.01': 6.0, SAE: 5.0 }
    },
    keywords: ['gim', 'maintenance', 'industriel', 'diagnostic', 'sûreté', 'fiabilité', 'pluritechnique']
  },
  {
    id: 'mt2e',
    name: "BUT MT2E (Métiers de la Transition & de l'Efficacité Énergétiques)",
    shortName: 'MT2E / GTE',
    competences: [
      { id: 'c1', code: 'UE 1', name: 'Dimensionner des installations énergétiques' },
      { id: 'c2', code: 'UE 2', name: 'Optimiser la performance énergétique des bâtiments' },
      { id: 'c3', code: 'UE 3', name: 'Mettre en œuvre des énergies renouvelables et décarbonées' }
    ],
    defaultSubjectCoefs: {
      'R1.01': 4.0, 'R1.02': 3.5, 'R1.03': 3.5, 'R1.04': 3.0, 'R1.05': 3.0,
      'R1.06': 2.5, 'R1.07': 1.5, 'R1.08': 1.5, SAE: 5.0, STAGE: 10.0
    },
    semesterCoefs: {
      S1: { 'R1.01': 4.0, 'R1.02': 3.5, 'R1.03': 3.5, 'R1.04': 3.0, 'R1.05': 3.0, 'R1.06': 2.5, 'R1.07': 1.5, 'R1.08': 1.5, 'SAE 1.01': 5.0, SAE: 5.0 },
      S2: { 'R2.01': 4.0, 'R2.02': 3.5, 'R2.03': 3.5, 'R2.04': 3.0, 'R2.05': 3.0, 'R2.06': 1.5, 'R2.07': 1.5, 'SAE 2.01': 5.0, SAE: 5.0 },
      S3: { 'R3.01': 4.0, 'R3.02': 3.5, 'R3.03': 3.5, 'R3.04': 3.0, 'SAE 3.01': 5.0, SAE: 5.0 },
      S4: { 'R4.01': 3.5, 'R4.02': 3.5, 'SAE 4.01': 5.0, STAGE: 8.0, SAE: 5.0 },
      S5: { 'R5.01': 3.5, 'R5.02': 3.5, 'SAE 5.01': 6.0, SAE: 5.0 },
      S6: { STAGE: 10.0, ALTERNANCE: 10.0, 'SAE 6.01': 6.0, SAE: 5.0 }
    },
    keywords: ['mt2e', 'gte', 'thermique', 'énergétique', 'énergie', 'fluides', 'climatisation', 'hvac', 'renouvelable', 'chaleur']
  },
  {
    id: 'custom',
    name: 'Autre formation / Coefficients libres',
    shortName: 'Personnalisé',
    competences: [{ id: 'c1', code: 'UE 1', name: 'Moyenne générale pondérée' }],
    defaultSubjectCoefs: {},
    semesterCoefs: {},
    keywords: []
  }
];

export interface DetectedAcademicInfo {
  department: DepartmentConfig;
  semesterId: string;
  confidence: number;
  detectedFrom: string[];
}

export function detectDepartmentAndSemester(
  ues: Array<{ code?: string; name: string }>,
  semesterTitle = ''
): DetectedAcademicInfo {
  const allText = [semesterTitle, ...ues.map((u) => `${u.code || ''} ${u.name}`)]
    .join(' ')
    .toLowerCase();

  let detectedSemester = 'S1';
  const semMatches: Record<string, number> = { S1: 0, S2: 0, S3: 0, S4: 0, S5: 0, S6: 0 };

  ues.forEach((u) => {
    const text = `${u.code || ''} ${u.name}`.toUpperCase();
    for (let i = 1; i <= 6; i++) {
      if (
        text.includes(`R${i}.`) ||
        text.includes(`R${i}0`) ||
        text.includes(`R${i}1`) ||
        text.includes(`SAE ${i}`) ||
        text.includes(`SAE${i}`) ||
        text.includes(`SAÉ ${i}`) ||
        text.includes(`SAÉ${i}`) ||
        text.includes(`-S${i}`) ||
        text.includes(`_S${i}`) ||
        text.includes(` S${i} `)
      ) {
        semMatches[`S${i}`] += 3;
      }
    }
  });

  const lowerTitle = semesterTitle.toLowerCase();
  for (let i = 1; i <= 6; i++) {
    if (lowerTitle.includes(`semestre ${i}`) || lowerTitle.includes(`sem ${i}`) || lowerTitle.includes(`s${i}`)) {
      semMatches[`S${i}`] += 6;
    }
  }

  let maxSemScore = 0;
  Object.entries(semMatches).forEach(([sem, score]) => {
    if (score > maxSemScore) {
      maxSemScore = score;
      detectedSemester = sem;
    }
  });

  let bestDept = IUT_DEPARTMENTS[0];
  let maxDeptScore = 0;
  const matchEvidence: string[] = [];

  for (const dept of IUT_DEPARTMENTS) {
    if (dept.id === 'custom') continue;
    let score = 0;
    for (const kw of dept.keywords) {
      if (allText.includes(kw.toLowerCase())) {
        score += kw.length > 4 ? 3 : 1;
        if (score <= 6) matchEvidence.push(kw);
      }
    }
    if (score > maxDeptScore) {
      maxDeptScore = score;
      bestDept = dept;
    }
  }

  return {
    department: maxDeptScore > 0 ? bestDept : IUT_DEPARTMENTS[0],
    semesterId: detectedSemester,
    confidence: Math.min(1, maxDeptScore / 10),
    detectedFrom: Array.from(new Set(matchEvidence)).slice(0, 4)
  };
}
