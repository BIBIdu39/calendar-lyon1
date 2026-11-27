/**
 * Matrice officielle des coefficients du BUT Informatique (IUT de Lyon / Université Lyon 1).
 * Réutilisée depuis App_Notes_V6.
 */

export type CompetencyId = 'c1' | 'c2' | 'c3' | 'c4' | 'c5' | 'c6';

export interface CompetencyCoefficients {
  c1?: number;
  c2?: number;
  c3?: number;
  c4?: number;
  c5?: number;
  c6?: number;
}

export interface ButSubjectMatrixItem {
  codePN: string;
  subCodePN?: string;
  codeApogee?: string;
  name: string;
  coeffs: CompetencyCoefficients;
  c1?: number;
  c2?: number;
  c3?: number;
  c4?: number;
  c5?: number;
  c6?: number;
}

export interface CompetencyInfo {
  id: CompetencyId;
  code: string;
  name: string;
  shortName: string;
  description: string;
}

export const BUT_COMPETENCY_NAMES: Record<CompetencyId, string> = {
  c1: "Réaliser un développement d'application",
  c2: 'Optimiser des applications informatiques',
  c3: 'Administrer des systèmes communicants',
  c4: "Gérer des données de l'information",
  c5: 'Conduire un projet informatique',
  c6: "Collaborer au sein d'une équipe informatique"
};

export const BUT_COMPETENCIES: CompetencyInfo[] = [
  {
    id: 'c1',
    code: 'UE 1',
    name: "Réaliser un développement d'application",
    shortName: 'Réaliser',
    description: 'Concevoir, coder, tester et intégrer une solution informatique'
  },
  {
    id: 'c2',
    code: 'UE 2',
    name: 'Optimiser des applications informatiques',
    shortName: 'Optimiser',
    description: 'Proposer des applications informatiques optimisées en temps et ressources'
  },
  {
    id: 'c3',
    code: 'UE 3',
    name: 'Administrer des systèmes communicants',
    shortName: 'Administrer',
    description: 'Installer, configurer, mettre à disposition et sécuriser des infrastructures'
  },
  {
    id: 'c4',
    code: 'UE 4',
    name: "Gérer des données de l'information",
    shortName: 'Gérer',
    description: 'Concevoir, administrer et exploiter des bases de données'
  },
  {
    id: 'c5',
    code: 'UE 5',
    name: 'Conduire un projet informatique',
    shortName: 'Conduire',
    description: 'Appliquer une démarche de suivi de projet et satisfaire les besoins client'
  },
  {
    id: 'c6',
    code: 'UE 6',
    name: "Collaborer au sein d'une équipe informatique",
    shortName: 'Collaborer',
    description: 'Travailler en équipe, communiquer professionnellement et évoluer dans un cadre éthique'
  }
];

export function getCompetencyNames(): Record<CompetencyId, string> {
  return BUT_COMPETENCY_NAMES;
}

export const BUT1_S1_MATRIX: ButSubjectMatrixItem[] = [
  { codePN: 'S1.01', codeApogee: 'A6BS111', name: "Implémentation d'un besoin client", coeffs: { c1: 40 }, c1: 40 },
  { codePN: 'S1.02', codeApogee: 'A6BS121', name: "Comparaison d'approche algorithmiques", coeffs: { c2: 40 }, c2: 40 },
  { codePN: 'S1.03', codeApogee: 'A6BS131', name: "Installation d'un poste pour le développement", coeffs: { c3: 40 }, c3: 40 },
  { codePN: 'S1.04', codeApogee: 'A6BS141', name: "Création d'une base de données", coeffs: { c4: 40 }, c4: 40 },
  { codePN: 'S1.05', codeApogee: 'A6BS151', name: 'Recueil des besoins', coeffs: { c5: 40 }, c5: 40 },
  { codePN: 'S1.06', codeApogee: 'A6BS161', name: "Découverte de l'environnement économique et écologique", coeffs: { c6: 40 }, c6: 40 },
  { codePN: 'R1.01', subCodePN: 'R1.01-1', codeApogee: 'A6BRT109', name: 'Initiation au développement (Partie 1)', coeffs: { c1: 18, c2: 10 }, c1: 18, c2: 10 },
  { codePN: 'R1.01', subCodePN: 'R1.01-2', codeApogee: 'A6BRT110', name: 'Initiation au développement (Partie 2)', coeffs: { c1: 24, c2: 14 }, c1: 24, c2: 14 },
  { codePN: 'R1.02', codeApogee: 'A6BRT102', name: "Développement d'interfaces web", coeffs: { c1: 12, c5: 18, c6: 5 }, c1: 12, c5: 18, c6: 5 },
  { codePN: 'R1.03', codeApogee: 'A6BRT103', name: "Introduction à l'architecture des ordinateurs", coeffs: { c2: 3, c3: 21 }, c2: 3, c3: 21 },
  { codePN: 'R1.04', codeApogee: 'A6BRT104', name: "Introduction aux systèmes d'exploitation et à leur fonctionnement", coeffs: { c2: 3, c3: 21 }, c2: 3, c3: 21 },
  { codePN: 'R1.05', subCodePN: 'R1.05-1', codeApogee: 'A6BR1411', name: 'Bases de données & SQL (Conception BD)', coeffs: { c4: 14 }, c4: 14 },
  { codePN: 'R1.05', subCodePN: 'R1.05-2', codeApogee: 'A6BR1412', name: 'Bases de données & SQL (SQL)', coeffs: { c4: 22 }, c4: 22 },
  { codePN: 'R1.06', codeApogee: 'A6BRT105', name: 'Mathématiques discrètes', coeffs: { c2: 15, c4: 18 }, c2: 15, c4: 18 },
  { codePN: 'R1.07', codeApogee: 'A6BRS121', name: 'Outils mathématiques fondamentaux', coeffs: { c2: 15 }, c2: 15 },
  { codePN: 'R1.08', codeApogee: 'A6BRT108', name: 'Gestion des organisations', coeffs: { c5: 27, c6: 11 }, c5: 27, c6: 11 },
  { codePN: 'R1.09', codeApogee: 'A6BRT107', name: 'Economie durable et numérique', coeffs: { c4: 6, c6: 11 }, c4: 6, c6: 11 },
  { codePN: 'R1.10', codeApogee: 'A6BRT101', name: 'Anglais technique', coeffs: { c1: 6, c3: 12, c6: 11 }, c1: 6, c3: 12, c6: 11 },
  { codePN: 'R1.11', codeApogee: 'A6BRT106', name: 'Bases de la communication', coeffs: { c3: 6, c5: 15, c6: 11 }, c3: 6, c5: 15, c6: 11 },
  { codePN: 'R1.12', codeApogee: 'A6BRS161', name: 'Projet Professionnel et Personnel', coeffs: { c6: 11 }, c6: 11 }
];

export const BUT1_S2_MATRIX: ButSubjectMatrixItem[] = [
  { codePN: 'S2.01', codeApogee: 'A6BS211', name: "Développement d'une application", coeffs: { c1: 38 }, c1: 38 },
  { codePN: 'S2.02', codeApogee: 'A6BS221', name: "Exploration algorithmique d'un problème", coeffs: { c2: 38 }, c2: 38 },
  { codePN: 'S2.03', codeApogee: 'A6BS231', name: 'Installation de services réseau', coeffs: { c3: 38 }, c3: 38 },
  { codePN: 'S2.04', codeApogee: 'A6BS241', name: "Exploitation d'une base de données", coeffs: { c4: 38 }, c4: 38 },
  { codePN: 'S2.05', codeApogee: 'A6BS251', name: "Gestion d'un projet", coeffs: { c5: 38 }, c5: 38 },
  { codePN: 'S2.06', codeApogee: 'A6BS261', name: "Organisation d'un travail d'équipe", coeffs: { c6: 38 }, c6: 38 },
  { codePN: 'P2.01', codeApogee: 'A6BS212', name: 'Portfolio', coeffs: { c1: 2, c2: 2, c3: 2, c4: 2, c5: 2, c6: 2 }, c1: 2, c2: 2, c3: 2, c4: 2, c5: 2, c6: 2 },
  { codePN: 'R2.01', subCodePN: 'R2.01-2', codeApogee: 'A6BRT207', name: 'Développement orienté objets (Modélisation OO)', coeffs: { c1: 6, c2: 4 }, c1: 6, c2: 4 },
  { codePN: 'R2.01', subCodePN: 'R2.01-1', codeApogee: 'A6BRT208', name: 'Développement orienté objets (Java)', coeffs: { c1: 10, c2: 8 }, c1: 10, c2: 8 },
  { codePN: 'R2.01', subCodePN: 'R2.01-3', codeApogee: 'A6BRT209', name: 'Développement orienté objets (SDD)', coeffs: { c1: 5, c2: 3 }, c1: 5, c2: 3 },
  { codePN: 'R2.02', codeApogee: 'A6BRT203', name: "Dév. d'apps IHM", coeffs: { c1: 21, c5: 3, c6: 4 }, c1: 21, c5: 3, c6: 4 },
  { codePN: 'R2.03', codeApogee: 'A6BRT202', name: 'Qualité dév.', coeffs: { c1: 12, c5: 6 }, c1: 12, c5: 6 },
  { codePN: 'R2.04', codeApogee: 'A6BRT205', name: 'Fonctionnement bas niveau', coeffs: { c2: 12, c3: 36 }, c2: 12, c3: 36 },
  { codePN: 'R2.05', codeApogee: 'A6BRS231', name: 'Communication et service réseau', coeffs: { c3: 15 }, c3: 15 },
  { codePN: 'R2.06', codeApogee: 'A6BRS241', name: 'Exploitation BD', coeffs: { c4: 30 }, c4: 30 },
  { codePN: 'R2.07', codeApogee: 'A6BRT204', name: 'Graphes', coeffs: { c2: 21, c5: 6 }, c2: 21, c5: 6 },
  { codePN: 'R2.08', codeApogee: 'A6BRS242', name: 'Stats descriptives', coeffs: { c4: 12 }, c4: 12 },
  { codePN: 'R2.09', codeApogee: 'A6BRS222', name: 'Méthodes num.', coeffs: { c2: 12 }, c2: 12 },
  { codePN: 'R2.10', subCodePN: 'R2.10-1', codeApogee: 'A6BRS251', name: 'Gestion de projet et des organisations (Gestion)', coeffs: { c5: 30 }, c5: 30 },
  { codePN: 'R2.10', subCodePN: 'R2.10-2', codeApogee: 'A6BRS243', name: 'Gestion de projet et des organisations (Gestion de projet)', coeffs: { c4: 12 }, c4: 12 },
  { codePN: 'R2.11', codeApogee: 'A6BRS261', name: 'Droit', coeffs: { c6: 17 }, c6: 17 },
  { codePN: 'R2.12', codeApogee: 'A6BRT206', name: 'Anglais entreprise', coeffs: { c3: 6, c4: 6, c5: 6, c6: 17 }, c3: 6, c4: 6, c5: 6, c6: 17 },
  { codePN: 'R2.13', codeApogee: 'A6BRT201', name: 'Comm. prof.', coeffs: { c1: 6, c3: 3, c5: 9, c6: 11 }, c1: 6, c3: 3, c5: 9, c6: 11 },
  { codePN: 'R2.14', codeApogee: 'A6BRS262', name: 'PPP', coeffs: { c6: 11 }, c6: 11 }
];

export const BUT2_S3_RA_MATRIX: ButSubjectMatrixItem[] = [
  { codePN: 'S3.A.01', name: "Développement d'application", coeffs: { c1: 40, c2: 40, c3: 40, c4: 40, c5: 40, c6: 40 }, c1: 40, c2: 40, c3: 40, c4: 40, c5: 40, c6: 40 },
  { codePN: 'R3.01', subCodePN: 'R3.01-1', name: 'Développement Web (JavaScript)', coeffs: { c1: 7, c2: 3, c3: 2, c4: 5 }, c1: 7, c2: 3, c3: 2, c4: 5 },
  { codePN: 'R3.01', subCodePN: 'R3.01-2', name: 'Développement Web (PHP)', coeffs: { c1: 8, c2: 2, c3: 3, c4: 5 }, c1: 8, c2: 2, c3: 3, c4: 5 },
  { codePN: 'R3.02', name: 'Dév. efficace (algo avancé)', coeffs: { c1: 10, c2: 13 }, c1: 10, c2: 13 },
  { codePN: 'R3.03', name: 'Analyse', coeffs: { c1: 12, c2: 5, c5: 10 }, c1: 12, c2: 5, c5: 10 },
  { codePN: 'R3.04', name: 'Qualité de développement', coeffs: { c1: 15, c5: 8, c6: 5 }, c1: 15, c5: 8, c6: 5 },
  { codePN: 'R3.05', name: 'Prog. système', coeffs: { c3: 22 }, c3: 22 },
  { codePN: 'R3.06', name: 'Archi. Réseaux', coeffs: { c2: 5, c3: 18 }, c2: 5, c3: 18 },
  { codePN: 'R3.07', name: 'SQL et programmation', coeffs: { c4: 25 }, c4: 25 },
  { codePN: 'R3.08', name: 'Probabilités', coeffs: { c2: 17, c4: 5 }, c2: 17, c4: 5 },
  { codePN: 'R3.09', name: 'Cryptographie', coeffs: { c2: 10, c3: 10, c4: 5 }, c2: 10, c3: 10, c4: 5 },
  { codePN: 'R3.10', name: 'Management SI', coeffs: { c4: 10, c5: 18, c6: 16 }, c4: 10, c5: 18, c6: 16 },
  { codePN: 'R3.11', name: 'Droit contrats et num.', coeffs: { c1: 8, c4: 5, c5: 10 }, c1: 8, c4: 5, c5: 10 },
  { codePN: 'R3.12', name: 'Anglais', coeffs: { c2: 5, c3: 5, c5: 7, c6: 8 }, c2: 5, c3: 5, c5: 7, c6: 8 },
  { codePN: 'R3.13', name: 'Comm. prof.', coeffs: { c5: 7, c6: 16 }, c5: 7, c6: 16 },
  { codePN: 'R3.14', name: 'PPP', coeffs: { c6: 15 }, c6: 15 }
];

export const BUT2_S4_RA_MATRIX: ButSubjectMatrixItem[] = [
  { codePN: 'S4.A.01', name: "Développement d'application", coeffs: { c1: 15, c2: 15, c3: 15, c4: 15, c5: 15, c6: 15 }, c1: 15, c2: 15, c3: 15, c4: 15, c5: 15, c6: 15 },
  { codePN: 'S4.St', name: 'Stage', coeffs: { c1: 40, c2: 40, c3: 40, c4: 40, c5: 40, c6: 40 }, c1: 40, c2: 40, c3: 40, c4: 40, c5: 40, c6: 40 },
  { codePN: 'P4.01', name: 'Portfolio', coeffs: { c1: 5, c2: 5, c3: 5, c4: 5, c5: 5, c6: 5 }, c1: 5, c2: 5, c3: 5, c4: 5, c5: 5, c6: 5 },
  { codePN: 'R4.01', name: 'Architecture logicielle', coeffs: { c1: 16, c3: 12, c6: 4 }, c1: 16, c3: 12, c6: 4 },
  { codePN: 'R4.02', name: 'Qualité de développement', coeffs: { c1: 8, c5: 10 }, c1: 8, c5: 10 },
  { codePN: 'R4.03', name: 'Qualité & non-relationnel', coeffs: { c4: 18 }, c4: 18 },
  { codePN: 'R4.04', name: "Méthodes d'optimisation", coeffs: { c2: 12 }, c2: 12 },
  { codePN: 'R4.05', name: 'Anglais', coeffs: { c2: 4, c6: 13 }, c2: 4, c6: 13 },
  { codePN: 'R4.06', name: 'Comm. interne', coeffs: { c4: 6, c6: 13 }, c4: 6, c6: 13 },
  { codePN: 'R4.07', name: 'PPP', coeffs: { c6: 10 }, c6: 10 },
  { codePN: 'R4.A.08', name: 'Virtualisation', coeffs: { c3: 28 }, c3: 28 },
  { codePN: 'R4.A.09', name: 'Management avancé SI', coeffs: { c2: 4, c5: 22 }, c2: 4, c5: 22 },
  { codePN: 'R4.A.10', name: 'Complément web', coeffs: { c1: 8, c2: 4, c4: 8, c5: 4 }, c1: 8, c2: 4, c4: 8, c5: 4 },
  { codePN: 'R4.A.11', name: 'Développement mobile', coeffs: { c1: 8, c2: 4, c4: 8, c5: 4 }, c1: 8, c2: 4, c4: 8, c5: 4 },
  { codePN: 'R4.A.12', name: 'Automates', coeffs: { c2: 12 }, c2: 12 }
];

export const BUT2_S3_DACS_MATRIX: ButSubjectMatrixItem[] = [
  { codePN: 'S3.B.01', subCodePN: 'S3.B.01-1', name: 'SAÉ 3.B.01 (Projet)', coeffs: { c1: 20, c2: 20, c3: 20, c4: 20, c5: 20, c6: 20 }, c1: 20, c2: 20, c3: 20, c4: 20, c5: 20, c6: 20 },
  { codePN: 'S3.B.01', subCodePN: 'S3.B.01-2', name: 'SAÉ 3.B.01 (Alternance)', coeffs: { c1: 20, c2: 20, c3: 20, c4: 20, c5: 20, c6: 20 }, c1: 20, c2: 20, c3: 20, c4: 20, c5: 20, c6: 20 },
  { codePN: 'R3.01', subCodePN: 'DEV 3.0-1', name: 'Développement Web (PHP)', coeffs: { c1: 15 }, c1: 15 },
  { codePN: 'R3.01', subCodePN: 'DEV 3.0-2', name: 'Développement Web (PHP Symfony)', coeffs: { c1: 15 }, c1: 15 },
  { codePN: 'DEV 3.1', name: 'Algorithmique', coeffs: { c2: 60 }, c2: 60 },
  { codePN: 'R3.05', name: 'Programmation système et réseaux', coeffs: { c1: 30 }, c1: 30 },
  { codePN: 'R3.06', name: 'Architecture des réseaux', coeffs: { c3: 35 }, c3: 35 },
  { codePN: 'R3.08', name: 'Probabilités', coeffs: { c4: 30 }, c4: 30 },
  { codePN: 'R3.09', name: 'Cryptographie', coeffs: { c3: 25 }, c3: 25 },
  { codePN: 'R3.10', name: 'Management SI', coeffs: { c5: 60 }, c5: 60 },
  { codePN: 'R3.11', name: 'Droit contrats et num.', coeffs: { c4: 30 }, c4: 30 },
  { codePN: 'R3.12', name: 'Anglais', coeffs: { c6: 23 }, c6: 23 },
  { codePN: 'R3.13', name: 'Communication professionnelle', coeffs: { c6: 27 }, c6: 27 },
  { codePN: 'R3.14', name: 'PPP', coeffs: { c6: 10 }, c6: 10 }
];

export const BUT2_S4_DACS_MATRIX: ButSubjectMatrixItem[] = [
  { codePN: 'S4.B.01', subCodePN: 'S4.B.01-1', name: 'SAÉ 4.B.01 (Projet)', coeffs: { c1: 34, c2: 20, c3: 20, c4: 20, c5: 20, c6: 20 }, c1: 34, c2: 20, c3: 20, c4: 20, c5: 20, c6: 20 },
  { codePN: 'S4.B.01', subCodePN: 'S4.B.01-2', name: 'SAÉ 4.B.01 (Alternance)', coeffs: { c1: 66, c2: 40, c3: 40, c4: 40, c5: 40, c6: 40 }, c1: 66, c2: 40, c3: 40, c4: 40, c5: 40, c6: 40 },
  { codePN: 'R3.07', name: 'Optimiser une BD', coeffs: { c4: 40 }, c4: 40 },
  { codePN: 'R4.05', name: 'Anglais', coeffs: { c6: 18 }, c6: 18 },
  { codePN: 'R4.06', name: 'Communication dans les organisations', coeffs: { c6: 15 }, c6: 15 },
  { codePN: 'R4.07', name: 'PPP', coeffs: { c6: 7 }, c6: 7 },
  { codePN: 'R5.B.10', name: "Domaine d'application", coeffs: { c2: 40 }, c2: 40 },
  { codePN: 'R4.B.09', name: 'Approfondissement des SI', coeffs: { c5: 40 }, c5: 40 },
  { codePN: 'R4.B.08', name: 'Virtualisation', coeffs: { c3: 9 }, c3: 9 },
  { codePN: 'R4.B.10', name: 'Cryptographie pour la communication', coeffs: { c3: 8 }, c3: 8 },
  { codePN: 'R4.B.11', name: 'Réseau avancé', coeffs: { c3: 13 }, c3: 13 },
  { codePN: 'R4.B.12', name: 'Sécurité sys. et réseaux', coeffs: { c3: 10 }, c3: 10 }
];

export const BUT2_S3_AGED_MATRIX: ButSubjectMatrixItem[] = BUT2_S3_RA_MATRIX;

export const BUT2_S4_AGED_MATRIX: ButSubjectMatrixItem[] = [
  { codePN: 'S4.A.01', name: "Développement d'application", coeffs: { c1: 15, c2: 15, c3: 15, c4: 15, c5: 15, c6: 15 }, c1: 15, c2: 15, c3: 15, c4: 15, c5: 15, c6: 15 },
  { codePN: 'S4.St', name: 'Stage', coeffs: { c1: 40, c2: 40, c3: 40, c4: 40, c5: 40, c6: 40 }, c1: 40, c2: 40, c3: 40, c4: 40, c5: 40, c6: 40 },
  { codePN: 'P4.01', name: 'Portfolio', coeffs: { c1: 5, c2: 5, c3: 5, c4: 5, c5: 5, c6: 5 }, c1: 5, c2: 5, c3: 5, c4: 5, c5: 5, c6: 5 },
  { codePN: 'R4.01', name: 'Architecture logicielle', coeffs: { c1: 27, c3: 7, c6: 4 }, c1: 27, c3: 7, c6: 4 },
  { codePN: 'R4.02', name: 'Qualité de développement', coeffs: { c1: 13, c5: 13 }, c1: 13, c5: 13 },
  { codePN: 'R4.03', name: 'Qualité & non-relationnel', coeffs: { c4: 14 }, c4: 14 },
  { codePN: 'R4.04', name: "Méthodes d'optimisation", coeffs: { c2: 18 }, c2: 18 },
  { codePN: 'R4.05', name: 'Anglais', coeffs: { c2: 4, c6: 13 }, c2: 4, c6: 13 },
  { codePN: 'R4.06', name: 'Comm. interne', coeffs: { c4: 4, c6: 13 }, c4: 4, c6: 13 },
  { codePN: 'R4.07', name: 'PPP', coeffs: { c6: 10 }, c6: 10 },
  { codePN: 'R4.C.08', name: 'Cryptographie et sécurité', coeffs: { c2: 7, c3: 13, c4: 4 }, c2: 7, c3: 13, c4: 4 },
  { codePN: 'R4.C.09', name: 'Réseau avancé', coeffs: { c3: 20 }, c3: 20 },
  { codePN: 'R4.C.10', subCodePN: 'R4.C.10-1', name: 'Introduction aux SID', coeffs: { c4: 6 }, c4: 6 },
  { codePN: 'R4.C.10', subCodePN: 'R4.C.10-2', name: 'Modélisation Décisionnelle', coeffs: { c4: 8 }, c4: 8 },
  { codePN: 'R4.C.11', name: 'Management avancé SI', coeffs: { c2: 11, c4: 4, c5: 27 }, c2: 11, c4: 4, c5: 27 }
];

function normalizeIdentifier(str: string): string {
  if (!str) return '';
  return str
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toUpperCase()
    .replace(/[^A-Z0-9]/g, '');
}

export function normalizeSemesterId(semesterId: string): string {
  if (!semesterId) return 'S1';
  const upper = semesterId.trim().toUpperCase();
  const match = upper.match(/S?([0-9]+)/);
  if (match) return 'S' + match[1];
  return upper;
}

export function normalizeParcours(parcours?: string): 'A' | 'B' | 'C' {
  if (!parcours) return 'A';
  const upper = parcours.trim().toUpperCase();
  if (upper.includes('DACS') || upper === 'B') return 'B';
  if (upper.includes('AGED') || upper === 'C') return 'C';
  return 'A';
}

export function getSemesterMatrix(semesterId: string, parcours?: string): ButSubjectMatrixItem[] {
  const sem = normalizeSemesterId(semesterId);
  const p = normalizeParcours(parcours);

  switch (sem) {
    case 'S1':
      return BUT1_S1_MATRIX;
    case 'S2':
      return BUT1_S2_MATRIX;
    case 'S3':
      if (p === 'B') return BUT2_S3_DACS_MATRIX;
      if (p === 'C') return BUT2_S3_AGED_MATRIX;
      return BUT2_S3_RA_MATRIX;
    case 'S4':
      if (p === 'B') return BUT2_S4_DACS_MATRIX;
      if (p === 'C') return BUT2_S4_AGED_MATRIX;
      return BUT2_S4_RA_MATRIX;
    default:
      return [];
  }
}

export function findSubjectInMatrix(
  subjectCodeOrName: string,
  semesterId: string,
  parcours?: string
): ButSubjectMatrixItem | undefined {
  if (!subjectCodeOrName) return undefined;
  const matrix = getSemesterMatrix(semesterId, parcours);
  if (!matrix || matrix.length === 0) return undefined;

  const normQuery = normalizeIdentifier(subjectCodeOrName);
  if (!normQuery) return undefined;

  const matchApogee = matrix.find((item) => {
    if (!item.codeApogee) return false;
    const normApo = normalizeIdentifier(item.codeApogee);
    return (
      normApo === normQuery ||
      (normApo.length >= 6 && normQuery.includes(normApo)) ||
      (normQuery.length >= 6 && normApo.includes(normQuery))
    );
  });
  if (matchApogee) return matchApogee;

  const matchSubCodeExact = matrix.find(
    (item) => item.subCodePN && normalizeIdentifier(item.subCodePN) === normQuery
  );
  if (matchSubCodeExact) return matchSubCodeExact;

  const matchSubCodeInQuery = matrix.find((item) => {
    if (!item.subCodePN) return false;
    const normSub = normalizeIdentifier(item.subCodePN);
    return normSub.length >= 4 && normQuery.includes(normSub);
  });
  if (matchSubCodeInQuery) return matchSubCodeInQuery;

  const matchCodePNExact = matrix.find((item) => normalizeIdentifier(item.codePN) === normQuery);
  if (matchCodePNExact) return matchCodePNExact;

  const matchCodePNInQuery = matrix.find((item) => {
    const normPN = normalizeIdentifier(item.codePN);
    if (normPN.length < 3 || !normQuery.includes(normPN)) return false;
    if (item.subCodePN) {
      const matchSub = item.subCodePN.match(/[-_.\s]([0-9]+)$/);
      if (matchSub) {
        const targetIdx = matchSub[1];
        for (let j = 1; j <= 4; j++) {
          if (String(j) !== targetIdx && normQuery.includes(`${normPN}${j}`)) {
            return false;
          }
        }
      }
    }
    return true;
  });
  if (matchCodePNInQuery) return matchCodePNInQuery;

  return matrix.find((item) => {
    const normName = normalizeIdentifier(item.name);
    return (
      normName === normQuery ||
      (normQuery.length >= 5 && normName.includes(normQuery)) ||
      (normName.length >= 5 && normQuery.includes(normName))
    );
  });
}
